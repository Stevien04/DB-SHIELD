variable "aws_region" {
  description = "Región de AWS donde se desplegará la infraestructura de DB-Shield"
  type        = string
  default     = "us-east-1"
}

variable "environment" {
  description = "Ambiente de despliegue (dev, staging, prod)"
  type        = string
  default     = "production"
}

variable "vpc_cidr" {
  description = "Rango CIDR para la VPC de DB-Shield"
  type        = string
  default     = "10.0.0.0/16"
}

variable "public_subnet_cidr" {
  description = "Rango CIDR para la subred pública de la aplicación"
  type        = string
  default     = "10.0.1.0/24"
}

variable "database_subnet_a_cidr" {
  description = "Rango CIDR para la subred de base de datos A"
  type        = string
  default     = "10.0.10.0/24"
}

variable "database_subnet_b_cidr" {
  description = "Rango CIDR para la subred de base de datos B (Multi-AZ)"
  type        = string
  default     = "10.0.11.0/24"
}

variable "instance_type" {
  description = "Tipo de instancia EC2 para el servidor de aplicación DB-Shield (VPS)"
  type        = string
  default     = "t3.medium"
}

variable "db_instance_class" {
  description = "Clase de instancia para la base de datos PostgreSQL RDS"
  type        = string
  default     = "db.t3.medium"
}

variable "db_allocated_storage" {
  description = "Almacenamiento asignado en GB para la base de datos relacional"
  type        = number
  default     = 20
}

variable "db_name" {
  description = "Nombre de la base de datos interna de DB-Shield"
  type        = string
  default     = "dbshield_internal"
}

variable "db_username" {
  description = "Nombre del usuario administrador de la base de datos"
  type        = string
  default     = "dbshield_admin"
}

variable "db_password" {
  description = "Contraseña maestra de la base de datos"
  type        = string
  sensitive   = true
  default     = "ShieldSecDb2026!MasterPass"
}
