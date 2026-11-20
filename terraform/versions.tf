terraform {
  required_version = ">= 1.5.0"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.30.0"
    }
  }
}

provider "aws" {
  region = var.aws_region

  default_tags {
    tags = {
      Project     = "DB-Shield"
      Environment = var.environment
      Course      = "Base de Datos II"
      University  = "Universidad Privada de Tacna"
      ManagedBy   = "Terraform"
    }
  }
}
