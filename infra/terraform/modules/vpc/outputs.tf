output "network_id" {
  description = "VPC network ID — feed to vm/pg/redis modules."
  value       = yandex_vpc_network.this.id
}

output "subnet_id" {
  description = "Primary subnet ID — feed to vm/pg/redis modules."
  value       = yandex_vpc_subnet.primary.id
}

output "subnet_zone" {
  description = "Availability zone of the primary subnet."
  value       = yandex_vpc_subnet.primary.zone
}
