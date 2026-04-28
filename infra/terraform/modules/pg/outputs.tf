output "cluster_id" {
  description = "PG cluster ID."
  value       = yandex_mdb_postgresql_cluster.this.id
}

output "host_fqdn" {
  description = "Internal FQDN — backend connects here. Format: c-<cluster>.rw.mdb.yandexcloud.net"
  value       = yandex_mdb_postgresql_cluster.this.host[0].fqdn
}

output "port" {
  description = "Connection port (pgbouncer)."
  value       = 6432
}

output "database_name" {
  description = "Application DB name."
  value       = var.database_name
}

output "database_user" {
  description = "Application DB user."
  value       = var.database_user
}

output "database_password" {
  description = "Generated DB password. Push to Lockbox; never log."
  value       = random_password.user.result
  sensitive   = true
}

output "connection_url" {
  description = "JDBC URL with sslmode=require. Drop into Lockbox as DATABASE_URL."
  value       = "jdbc:postgresql://${yandex_mdb_postgresql_cluster.this.host[0].fqdn}:6432/${var.database_name}?sslmode=require"
  sensitive   = true
}

output "security_group_id" {
  description = "PG security group ID."
  value       = yandex_vpc_security_group.this.id
}
