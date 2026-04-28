# Public DNS zone for the apex domain. Only the prod root creates this;
# staging consumes a *.staging.qleex.com subzone — see staging/dns.tf.
resource "yandex_dns_zone" "this" {
  count = var.create_zone ? 1 : 0

  zone        = "${var.zone_name}."
  name        = replace(var.zone_name, ".", "-")
  description = "Public DNS zone for ${var.zone_name}."
  folder_id   = var.folder_id
  public      = true
  labels      = var.labels
}

locals {
  zone_id = var.create_zone ? yandex_dns_zone.this[0].id : var.existing_zone_id
}

# A records. Each entry: name (relative or apex "@"), ttl, list of IPs.
resource "yandex_dns_recordset" "a" {
  for_each = var.a_records

  zone_id = local.zone_id
  name    = each.key == "@" ? "${var.zone_name}." : "${each.key}.${var.zone_name}."
  type    = "A"
  ttl     = each.value.ttl
  data    = each.value.values
}

resource "yandex_dns_recordset" "cname" {
  for_each = var.cname_records

  zone_id = local.zone_id
  name    = "${each.key}.${var.zone_name}."
  type    = "CNAME"
  ttl     = each.value.ttl
  data    = each.value.values
}

resource "yandex_dns_recordset" "txt" {
  for_each = var.txt_records

  zone_id = local.zone_id
  name    = each.key == "@" ? "${var.zone_name}." : "${each.key}.${var.zone_name}."
  type    = "TXT"
  ttl     = each.value.ttl
  # TXT records need each value double-quoted per RFC 1035.
  data = [for v in each.value.values : "\"${v}\""]
}

resource "yandex_dns_recordset" "mx" {
  for_each = var.mx_records

  zone_id = local.zone_id
  name    = each.key == "@" ? "${var.zone_name}." : "${each.key}.${var.zone_name}."
  type    = "MX"
  ttl     = each.value.ttl
  data    = each.value.values
}
