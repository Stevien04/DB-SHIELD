output "vpc_id" {
  description = "Identificador de la VPC de DB-Shield"
  value       = aws_vpc.dbshield_vpc.id
}

output "app_server_public_ip" {
  description = "Dirección IP pública del servidor VPS DB-Shield"
  value       = aws_instance.app_server.public_ip
}

output "rds_endpoint" {
  description = "Punto de enlace (Endpoint) de la base de datos PostgreSQL gestionada"
  value       = aws_db_instance.postgresql_instance.endpoint
}

output "rds_port" {
  description = "Puerto de conexión de la base de datos PostgreSQL"
  value       = aws_db_instance.postgresql_instance.port
}

output "backups_bucket_name" {
  description = "Nombre del bucket S3 para almacenamiento de respaldos"
  value       = aws_s3_bucket.backups_bucket.id
}

output "sql_proxy_entrypoint" {
  description = "Punto de acceso para el Proxy SQL seguro"
  value       = "${aws_instance.app_server.public_ip}:6543"
}
