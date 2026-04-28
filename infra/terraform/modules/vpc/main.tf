resource "yandex_vpc_network" "this" {
  name        = "qleex-${var.environment}-net"
  description = "Qleex ${var.environment} VPC"
  labels      = var.labels
}

resource "yandex_vpc_subnet" "primary" {
  name           = "qleex-${var.environment}-${var.zone}"
  description    = "Primary subnet (single-AZ for now)."
  zone           = var.zone
  network_id     = yandex_vpc_network.this.id
  v4_cidr_blocks = [var.subnet_cidr]
  labels         = var.labels
}
