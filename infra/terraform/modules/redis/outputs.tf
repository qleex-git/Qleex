output "cluster_id" {
  description = "Redis cluster ID."
  value       = yandex_mdb_redis_cluster.this.id
}

output "host_fqdn" {
  description = "Internal FQDN — backend Spring Data Redis client connects here."
  value       = yandex_mdb_redis_cluster.this.host[0].fqdn
}

output "port" {
  description = "Connection port. 6380 if TLS, 6379 if plain."
  value       = var.tls_enabled ? 6380 : 6379
}

output "password" {
  description = "Generated AUTH password. Push to Lockbox; never log."
  value       = random_password.auth.result
  sensitive   = true
}

output "security_group_id" {
  description = "Redis security group ID."
  value       = yandex_vpc_security_group.this.id
}
