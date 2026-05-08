resource "random_password" "auth" {
  length      = 32
  special     = false # Yandex Redis AUTH rejects most special chars
  min_lower   = 8
  min_upper   = 8
  min_numeric = 8
}

resource "yandex_vpc_security_group" "this" {
  name        = "qleex-${var.environment}-redis-sg"
  description = "Managed Redis ingress — app VM only."
  network_id  = var.network_id
  labels      = var.labels

  ingress {
    description       = "redis from app VM"
    protocol          = "TCP"
    port              = 6379
    security_group_id = var.app_security_group_id
  }

  ingress {
    description       = "redis TLS from app VM"
    protocol          = "TCP"
    port              = 6380
    security_group_id = var.app_security_group_id
  }

  egress {
    description    = "egress for service traffic"
    protocol       = "ANY"
    v4_cidr_blocks = ["0.0.0.0/0"]
    from_port      = 0
    to_port        = 65535
  }
}

resource "yandex_mdb_redis_cluster" "this" {
  name        = "qleex-${var.environment}-redis"
  description = "Qleex cache + rate-limit (${var.environment})."
  environment = var.environment == "prod" ? "PRODUCTION" : "PRESTABLE"
  network_id  = var.network_id
  folder_id   = var.folder_id
  labels      = var.labels

  security_group_ids = [yandex_vpc_security_group.this.id]

  config {
    password               = random_password.auth.result
    version                = var.redis_version
    maxmemory_policy       = var.maxmemory_policy
    timeout                = 0 # 0 = disable client idle timeout
    notify_keyspace_events = ""
  }

  resources {
    resource_preset_id = var.resource_preset_id
    disk_size          = var.disk_size_gb
    disk_type_id       = "network-ssd"
  }

  host {
    zone             = var.zone
    subnet_id        = var.subnet_id
    assign_public_ip = false
  }

  tls_enabled        = var.tls_enabled
  persistence_mode   = var.persistence_mode
  announce_hostnames = true
}
