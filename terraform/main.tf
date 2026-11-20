# ==============================================================================
# INFRAESTRUCTURA COMO CÓDIGO (IaC) - DB-SHIELD
# Proyecto: Base de Datos II - Universidad Privada de Tacna
# ==============================================================================

# 1. Red y Conectividad (VPC y Subredes)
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
  vpc_id                  = aws_vpc.dbshield_vpc.id
  cidr_block              = var.public_subnet_cidr
  availability_zone       = "${var.aws_region}a"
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

  # HTTP / HTTPS Frontend y Backend API
  ingress {
    description = "HTTP Nginx"
    from_port   = 80
    to_port     = 80
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }

  ingress {
    description = "HTTPS Seguro SSL"
    from_port   = 443
    to_port     = 443
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }

  # Proxy SQL con filtrado de amenazas en tiempo real
  ingress {
    description = "DB-Shield SQL Proxy Gateway"
    from_port   = 6543
    to_port     = 6543
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }

  # Salida permitida a Internet
  egress {
    from_port        = 0
    to_port          = 0
    protocol         = "-1"
    cidr_blocks      = ["0.0.0.0/0"]
    ipv6_cidr_blocks = ["::/0"]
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

  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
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

resource "aws_db_instance" "postgresql_instance" {
  identifier             = "dbshield-postgres-instance"
  engine                 = "postgres"
  engine_version         = "15.4"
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
  deletion_protection    = false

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
resource "aws_s3_bucket" "backups_bucket" {
  bucket        = "dbshield-database-backups-${var.environment}"
  force_destroy = false

  tags = {
    Name        = "dbshield-database-backups"
    Purpose     = "Disaster Recovery"
    RetentionDays = "30"
  }
}

resource "aws_s3_bucket_versioning" "backups_versioning" {
  bucket = aws_s3_bucket.backups_bucket.id
  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "backups_encryption" {
  bucket = aws_s3_bucket.backups_bucket.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}
