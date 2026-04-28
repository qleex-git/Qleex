output "zone_id" {
  description = "DNS zone ID — pass to dependent record modules."
  value       = local.zone_id
}

output "name_servers" {
  description = "Yandex authoritative name servers — set these at the registrar after first apply."
  value       = var.create_zone ? yandex_dns_zone.this[0].name_server : null
}
