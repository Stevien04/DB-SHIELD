# Tests de infraestructura de DB-Shield (terraform test, Terraform >= 1.7).
# Usan un proveedor AWS simulado: se ejecutan en CI sin credenciales ni costo y
# verifican las garantías de seguridad y disponibilidad del plan generado.

mock_provider "aws" {}

variables {
  db_password = "solo-para-tests-ci"
}

run "red_vpc_y_subredes" {
  command = plan

  assert {
    condition     = aws_vpc.dbshield_vpc.cidr_block == "10.0.0.0/16"
    error_message = "La VPC debe usar el rango 10.0.0.0/16."
  }
  assert {
    condition     = aws_vpc.dbshield_vpc.enable_dns_hostnames == true
    error_message = "La VPC debe tener DNS hostnames habilitado."
  }
  assert {
    condition     = aws_subnet.db_subnet_a.availability_zone != aws_subnet.db_subnet_b.availability_zone
    error_message = "Las subredes de base de datos deben estar en zonas de disponibilidad distintas (Multi-AZ)."
  }
  assert {
    # Sin valor explícito AWS no asigna IP pública (null en el plan = false).
    condition     = !coalesce(aws_subnet.db_subnet_a.map_public_ip_on_launch, false) && !coalesce(aws_subnet.db_subnet_b.map_public_ip_on_launch, false)
    error_message = "Las subredes de base de datos no deben asignar IP pública."
  }
}

run "base_de_datos_cifrada_y_privada" {
  command = plan

  assert {
    condition     = aws_db_instance.postgresql_instance.engine == "postgres"
    error_message = "El motor de la base interna debe ser PostgreSQL."
  }
  assert {
    condition     = aws_db_instance.postgresql_instance.storage_encrypted == true
    error_message = "El almacenamiento de RDS debe estar cifrado en reposo."
  }
  assert {
    condition     = coalesce(aws_db_instance.postgresql_instance.publicly_accessible, false) == false
    error_message = "RDS no debe ser accesible públicamente."
  }
  assert {
    condition     = aws_db_instance.postgresql_instance.backup_retention_period >= 7
    error_message = "RDS debe conservar respaldos automáticos al menos 7 días."
  }
}

run "acceso_a_postgresql_solo_desde_la_app" {
  command = plan

  assert {
    condition     = alltrue([for rule in aws_security_group.db_sg.ingress : rule.from_port == 5432 && rule.to_port == 5432])
    error_message = "El grupo de seguridad de la base solo debe abrir el puerto 5432."
  }
  assert {
    condition     = alltrue([for rule in aws_security_group.db_sg.ingress : length(coalesce(rule.cidr_blocks, [])) == 0])
    error_message = "El puerto 5432 no debe estar abierto a rangos CIDR (solo al grupo de la app)."
  }
}

run "servidor_de_aplicacion" {
  command = plan

  assert {
    condition     = aws_instance.app_server.root_block_device[0].encrypted == true
    error_message = "El disco raíz del servidor debe estar cifrado."
  }
  assert {
    condition     = toset([for rule in aws_security_group.app_sg.ingress : rule.from_port]) == toset([80, 443, 6543])
    error_message = "La app solo debe exponer HTTP (80), HTTPS (443) y el proxy SQL (6543)."
  }
}

run "bucket_de_respaldos" {
  command = plan

  assert {
    condition     = aws_s3_bucket_versioning.backups_versioning.versioning_configuration[0].status == "Enabled"
    error_message = "El bucket de respaldos debe tener versionado habilitado."
  }
  assert {
    condition     = one(one(aws_s3_bucket_server_side_encryption_configuration.backups_encryption.rule).apply_server_side_encryption_by_default).sse_algorithm == "AES256"
    error_message = "El bucket de respaldos debe cifrar con AES256 por defecto."
  }
  assert {
    condition     = aws_s3_bucket.backups_bucket.force_destroy == false
    error_message = "El bucket de respaldos no debe poder borrarse con contenido."
  }
}

run "endurecimiento_de_seguridad" {
  command = plan

  assert {
    condition     = aws_instance.app_server.metadata_options[0].http_tokens == "required"
    error_message = "La instancia debe exigir IMDSv2 (http_tokens = required)."
  }
  assert {
    condition = alltrue([
      aws_s3_bucket_public_access_block.backups_public_access.block_public_acls,
      aws_s3_bucket_public_access_block.backups_public_access.block_public_policy,
      aws_s3_bucket_public_access_block.backups_public_access.ignore_public_acls,
      aws_s3_bucket_public_access_block.backups_public_access.restrict_public_buckets,
    ])
    error_message = "El bucket de respaldos debe bloquear todo acceso público."
  }
  assert {
    condition     = alltrue([for rule in aws_security_group.db_sg.egress : rule.cidr_blocks == tolist(["10.0.0.0/16"])])
    error_message = "La base solo debe tener salida dentro de la VPC."
  }
  assert {
    condition     = aws_db_instance.postgresql_instance.deletion_protection && aws_db_instance.postgresql_instance.iam_database_authentication_enabled
    error_message = "RDS debe tener protección contra borrado y autenticación IAM."
  }
}
