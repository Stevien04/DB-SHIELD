# ==============================================================================
# INFRAESTRUCTURA COMO CÓDIGO (IaC) - DB-SHIELD
# Proyecto: Base de Datos II - Universidad Privada de Tacna
# ==============================================================================

# 1. Red y Conectividad (VPC y Subredes)
# Excepción documentada: VPC Flow Logs requiere CloudWatch Logs + rol IAM con costo
# recurrente; la telemetría de red se obtiene de Prometheus/Grafana en la instancia.
#tfsec:ignore:aws-ec2-require-vpc-flow-logs-for-all-vpcs
resource "aws_vpc" "dbshield_vpc" {
  cidr_block           = var.vpc_cidr
  enable_dns_hostnames = true
  enable_dns_support   = true

  tags = {
    Name = "dbshield-vpc"
  }
}

resource "aws_internet_gateway" "dbshield_igw" {
  vpc_id = aws_vpc.dbshield_vpc.id

  tags = {
    Name = "dbshield-igw"
  }
}

resource "aws_subnet" "public_subnet" {
  vpc_id            = aws_vpc.dbshield_vpc.id
  cidr_block        = var.public_subnet_cidr
  availability_zone = "${var.aws_region}a"
  # Excepción documentada: subred pública del servidor web (Nginx 80/443).
  #tfsec:ignore:aws-ec2-no-public-ip-subnet
  map_public_ip_on_launch = true

  tags = {
    Name = "dbshield-public-subnet"
  }
}

resource "aws_subnet" "db_subnet_a" {
  vpc_id            = aws_vpc.dbshield_vpc.id
  cidr_block        = var.database_subnet_a_cidr
  availability_zone = "${var.aws_region}a"

  tags = {
    Name = "dbshield-db-subnet-a"
  }
}

resource "aws_subnet" "db_subnet_b" {
  vpc_id            = aws_vpc.dbshield_vpc.id
  cidr_block        = var.database_subnet_b_cidr
  availability_zone = "${var.aws_region}b"

  tags = {
    Name = "dbshield-db-subnet-b"
  }
}

resource "aws_route_table" "public_rt" {
  vpc_id = aws_vpc.dbshield_vpc.id

  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.dbshield_igw.id
  }

  tags = {
    Name = "dbshield-public-rt"
  }
}

resource "aws_route_table_association" "public_assoc" {
  subnet_id      = aws_subnet.public_subnet.id
  route_table_id = aws_route_table.public_rt.id
}

# 2. Grupos de Seguridad (Firewalls a nivel de instancia)
resource "aws_security_group" "app_sg" {
  name        = "dbshield-app-sg"
  description = "Reglas de entrada y salida para el servidor DB-Shield (VPS)"
  vpc_id      = aws_vpc.dbshield_vpc.id

  # Excepción documentada: un servidor web público debe aceptar HTTP/HTTPS desde Internet
  # (HTTP solo redirige a HTTPS en Nginx).
  ingress {
    description = "HTTP Nginx (redireccion a HTTPS)"
    from_port   = 80
    to_port     = 80
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"] #tfsec:ignore:aws-ec2-no-public-ingress-sgr
  }

  ingress {
    description = "HTTPS Seguro SSL"
    from_port   = 443
    to_port     = 443
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"] #tfsec:ignore:aws-ec2-no-public-ingress-sgr
  }

  # Excepción documentada: el proxy SQL es el punto de entrada protegido para clientes
  # externos; autentica y filtra cada consulta antes de llegar a la base.
  ingress {
    description = "DB-Shield SQL Proxy Gateway"
    from_port   = 6543
    to_port     = 6543
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"] #tfsec:ignore:aws-ec2-no-public-ingress-sgr
  }

  # Excepción documentada: salida necesaria para actualizaciones del sistema, imágenes
  # Docker, certificados Let's Encrypt e integraciones (Jira, Telegram, Google).
  egress {
    description      = "Salida a Internet (actualizaciones e integraciones)"
    from_port        = 0
    to_port          = 0
    protocol         = "-1"
    cidr_blocks      = ["0.0.0.0/0"] #tfsec:ignore:aws-ec2-no-public-egress-sgr
    ipv6_cidr_blocks = ["::/0"]      #tfsec:ignore:aws-ec2-no-public-egress-sgr
  }

  tags = {
    Name = "dbshield-app-sg"
  }
}

resource "aws_security_group" "db_sg" {
  name        = "dbshield-database-sg"
  description = "Aislamiento de la base de datos interna solo accesible desde la app"
  vpc_id      = aws_vpc.dbshield_vpc.id

  ingress {
    description     = "Acceso PostgreSQL solo desde App Security Group"
    from_port       = 5432
    to_port         = 5432
    protocol        = "tcp"
    security_groups = [aws_security_group.app_sg.id]
  }

  # La base no necesita salir a Internet: solo responde dentro de la VPC.
  egress {
    description = "Salida restringida a la VPC"
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = [var.vpc_cidr]
  }

  tags = {
    Name = "dbshield-db-sg"
  }
}

# 3. Base de Datos Relacional Gestionada (RDS PostgreSQL)
resource "aws_db_subnet_group" "db_subnet_group" {
  name       = "dbshield-db-subnet-group"
  subnet_ids = [aws_subnet.db_subnet_a.id, aws_subnet.db_subnet_b.id]

  tags = {
    Name = "dbshield-db-subnet-group"
  }
}

# Excepción documentada: Performance Insights se omite por costo; el rendimiento se
# observa con las métricas de Prometheus/Grafana.
#tfsec:ignore:aws-rds-enable-performance-insights
resource "aws_db_instance" "postgresql_instance" {
  identifier             = "dbshield-postgres-instance"
  engine                 = "postgres"
  engine_version         = "16"
  instance_class         = var.db_instance_class
  allocated_storage      = var.db_allocated_storage
  max_allocated_storage  = 100
  storage_type           = "gp3"
  storage_encrypted      = true
  db_name                = var.db_name
  username               = var.db_username
  password               = var.db_password
  db_subnet_group_name   = aws_db_subnet_group.db_subnet_group.name
  vpc_security_group_ids = [aws_security_group.db_sg.id]
  skip_final_snapshot    = true
  deletion_protection    = true

  iam_database_authentication_enabled = true

  backup_retention_period = 7
  backup_window           = "03:00-04:00"
  maintenance_window      = "Sun:04:30-Sun:05:30"

  tags = {
    Name = "dbshield-rds-postgres"
  }
}

# 4. Servidor de Cómputo (VPS / Instancia EC2 DB-Shield)
resource "aws_instance" "app_server" {
  ami                         = "ami-0c7217cdde317cfec" # Ubuntu 22.04 LTS (HVM) en us-east-1
  instance_type               = var.instance_type
  subnet_id                   = aws_subnet.public_subnet.id
  vpc_security_group_ids      = [aws_security_group.app_sg.id]
  associate_public_ip_address = true

  root_block_device {
    volume_size           = 30
    volume_type           = "gp3"
    encrypted             = true
    delete_on_termination = true
  }

  # IMDSv2 obligatorio: evita el robo de credenciales por SSRF al servicio de metadatos.
  metadata_options {
    http_endpoint = "enabled"
    http_tokens   = "required"
  }

  user_data = <<-EOF
              #!/bin/bash
              apt-get update -y
              apt-get install -y docker.io docker-compose curl git
              systemctl enable docker
              systemctl start docker
              echo "DB-Shield Server Initialized" > /var/log/dbshield-init.log
              EOF

  tags = {
    Name = "dbshield-app-server"
  }
}

# 5. Bucket S3 Seguro para Estrategia de Copias de Seguridad (Disaster Recovery)
# Excepción documentada: el registro de accesos requiere un segundo bucket; el acceso
# al bucket queda bloqueado al público y auditado por AWS CloudTrail.
#tfsec:ignore:aws-s3-enable-bucket-logging
resource "aws_s3_bucket" "backups_bucket" {
  bucket        = "dbshield-database-backups-${var.environment}"
  force_destroy = false

  tags = {
    Name          = "dbshield-database-backups"
    Purpose       = "Disaster Recovery"
    RetentionDays = "30"
  }
}

resource "aws_s3_bucket_versioning" "backups_versioning" {
  bucket = aws_s3_bucket.backups_bucket.id
  versioning_configuration {
    status = "Enabled"
  }
}

# Excepción documentada: SSE-S3 (AES256) es suficiente; además los respaldos se cifran
# antes de salir del servidor (CMS AES-256 + RSA-4096, workflow 03).
#tfsec:ignore:aws-s3-encryption-customer-key
resource "aws_s3_bucket_server_side_encryption_configuration" "backups_encryption" {
  bucket = aws_s3_bucket.backups_bucket.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

# Bloqueo total de acceso público al bucket de respaldos.
resource "aws_s3_bucket_public_access_block" "backups_public_access" {
  bucket                  = aws_s3_bucket.backups_bucket.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}
