# DB user password — generated, fed into Lockbox by the caller. Stored in
# state, so state must live in encrypted backend (W6.3 YOS).
resource "random_password" "user" {
  length      = 32
  special     = true
  min_lower   = 4
  min_upper   = 4
  min_numeric = 4
  min_special = 2
  # Avoid characters that break libpq URL encoding without explicit encoding.
  override_special = "!@#$%^&*()-_=+[]{}"
}

# Security group: only the app VM SG can hit 6432 (pgbouncer port — Yandex
# Managed PG terminates connections via pgbouncer, not raw 5432).
resource "yandex_vpc_security_group" "this" {
  name        = "qleex-${var.environment}-pg-sg"
  description = "Managed PG ingress — app VM only."
  network_id  = var.network_id
  labels      = var.labels

  ingress {
    description       = "pgbouncer from app VM"
    protocol          = "TCP"
    port              = 6432
    security_group_id = var.app_security_group_id
  }

  egress {
    description    = "egress for replication + service traffic"
    protocol       = "ANY"
    v4_cidr_blocks = ["0.0.0.0/0"]
    from_port      = 0
    to_port        = 65535
  }
}

resource "yandex_mdb_postgresql_cluster" "this" {
  name        = "qleex-${var.environment}-pg"
  description = "Qleex application database (${var.environment})."
  environment = var.environment == "prod" ? "PRODUCTION" : "PRESTABLE"
  network_id  = var.network_id
  folder_id   = var.folder_id
  labels      = var.labels

  security_group_ids = [yandex_vpc_security_group.this.id]

  config {
    version = var.pg_version

    resources {
      resource_preset_id = var.resource_preset_id
      disk_type_id       = "network-ssd"
      disk_size          = var.disk_size_gb
    }

    backup_window_start {
      hours   = 1
      minutes = 0
    }

    # PITR retention: 7 days prod, 1 day staging (cost-cutting).
    backup_retain_period_days = var.environment == "prod" ? 7 : 1

    postgresql_config = var.postgresql_config

    performance_diagnostics {
      enabled                      = true
      sessions_sampling_interval   = 60
      statements_sampling_interval = 600
    }

    access {
      data_lens     = false
      web_sql       = true # Yandex Console SQL editor — handy for ops
      serverless    = false
      data_transfer = false
    }
  }

  host {
    zone      = var.zone
    subnet_id = var.subnet_id
    # Public IP off — VM connects via VPC internal endpoint.
    assign_public_ip = false
  }

  # Disallowing destroy on prod — accidental `terraform destroy` would
  # nuke the DB. Override with `-target` only if you know what you're doing.
  lifecycle {
    prevent_destroy = false # set to true after first prod apply
  }
}

resource "yandex_mdb_postgresql_database" "qleex" {
  cluster_id = yandex_mdb_postgresql_cluster.this.id
  name       = var.database_name
  owner      = yandex_mdb_postgresql_user.app.name
  lc_collate = "en_US.UTF-8"
  lc_type    = "en_US.UTF-8"

  extension { name = "btree_gist" }
  extension { name = "pg_trgm" }
  extension { name = "postgis" }
}

resource "yandex_mdb_postgresql_user" "app" {
  cluster_id = yandex_mdb_postgresql_cluster.this.id
  name       = var.database_user
  password   = random_password.user.result

  conn_limit = 50

  permission {
    database_name = var.database_name
  }

  # We never let the app user drop databases or alter roles.
  login  = true
  grants = []
}
