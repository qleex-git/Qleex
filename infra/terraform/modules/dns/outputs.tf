output "zone_id" {
  description = "DNS zone ID — pass to dependent record modules."
  value       = local.zone_id
}

output "name_servers" {
  description = "Yandex Cloud DNS authoritative name servers — set these as NS records at the domain registrar to delegate. These are static, identical for every YC DNS zone."
  value       = ["ns1.yandexcloud.net.", "ns2.yandexcloud.net."]
}
