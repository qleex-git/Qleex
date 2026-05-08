provider "yandex" {
  cloud_id  = var.cloud_id
  folder_id = var.folder_id
  zone      = var.zone

  # Auth resolution order:
  #   1. YC_TOKEN env var (IAM token from `yc iam create-token`).
  #   2. YC_SERVICE_ACCOUNT_KEY_FILE env var → service-account JSON key.
  #   3. ~/.config/yandex-cloud/config.yaml (yc CLI profile).
  # CI uses (2); local dev uses (3).
}

locals {
  labels = {
    environment = "prod"
    managed_by  = "opentofu"
    project     = "qleex"
  }
}

# ── Sanity probe ─────────────────────────────────────────────────────
data "yandex_resourcemanager_folder" "this" {
  folder_id = var.folder_id
}

output "folder_name" {
  description = "Resolved folder name — confirms the provider is wired."
  value       = data.yandex_resourcemanager_folder.this.name
}

# ── VPC ──────────────────────────────────────────────────────────────
module "vpc" {
  source      = "../../modules/vpc"
  environment = "prod"
  zone        = var.zone
  labels      = local.labels
}

# ── Lockbox app-env ──────────────────────────────────────────────────
# Stub bundle. Real payload populated post-apply via:
#   yc lockbox version add --secret-name qleex-prod-app-env --payload '...'
# Terraform-managed entries are a single PLACEHOLDER so the secret
# exists at apply time and the VM SA can be granted lockbox.payloadViewer
# on it. Externally-issued values (TG bot tokens, T-Bank, SMTP, VAPID,
# Sentry DSN) are added by the operator, not by Terraform — that
# matches the OPS_SECRETS.md "3-bucket mental model" (Lockbox / tfvars /
# GH Secret) we documented 2026-05-05.
module "app_env" {
  source = "../../modules/lockbox"

  environment = "prod"
  folder_id   = var.folder_id
  name        = "app-env"
  description = "Runtime env vars for backend + frontend. Populated by ops, not TF."
  labels      = local.labels

  entries = {
    PLACEHOLDER = "fill via yc lockbox version add"
  }
}

# ── S3 media bucket ──────────────────────────────────────────────────
# Master portfolio photos, master profile pics, salon covers. Public
# GET (frontend renders directly), DenyAnonymousWrites policy enforced.
module "media_bucket" {
  source = "../../modules/s3"

  environment               = "prod"
  folder_id                 = var.folder_id
  purpose                   = "media"
  public_read               = true
  versioning                = false
  cors_origins              = var.media_cors_origins
  lifecycle_expiration_days = 0
  enforce_signed_writes     = true # blocks anonymous PUT/DELETE despite public_read=true

  # Per-prefix orphan cleanup (W12.D #11). Match the prefixes
  # backend/frontend actually upload to.
  orphan_prefixes = {
    "uploads/temp/"      = { days = 7 }
    "portfolio/orphans/" = { days = 30 }
  }
}

# ── S3 cold-backup bucket ────────────────────────────────────────────
# pg_dump → zstd → GPG → upload here. Versioning ON (extra safety),
# 90-day expiration covers weekly retention with monthly archive
# overlap.
#
# enforce_signed_writes = false matches the workaround applied to the
# tfstate bucket (see bootstrap/main.tf) — the policy's aws:userid
# match misbehaves on Yandex for static-key auth and would block our
# own backup uploads.
module "cold_backup_bucket" {
  source = "../../modules/s3"

  environment               = "prod"
  folder_id                 = var.folder_id
  purpose                   = "cold-backups"
  public_read               = false
  versioning                = true
  cors_origins              = []
  lifecycle_expiration_days = 90
  enforce_signed_writes     = false
}

# ── DNS zone (qleex.com — primary) ───────────────────────────────────
# We host the zone in Yandex Cloud DNS so Terraform manages all records
# (apex, master/admin/support/api/www, MX, SPF/DKIM/DMARC). Registrar
# (REG.RU / Cloudflare / etc) needs to point its NS records to the YC
# nameservers — see output `dns_zone_nameservers` for the values.
module "dns_zone" {
  source = "../../modules/dns"

  zone_name   = var.domain
  folder_id   = var.folder_id
  create_zone = true
  labels      = local.labels

  a_records = {
    "@"       = { ttl = 300, values = [module.vm.external_ip] }
    "www"     = { ttl = 300, values = [module.vm.external_ip] }
    "api"     = { ttl = 300, values = [module.vm.external_ip] }
    "master"  = { ttl = 300, values = [module.vm.external_ip] }
    "admin"   = { ttl = 300, values = [module.vm.external_ip] }
    "support" = { ttl = 300, values = [module.vm.external_ip] }
  }

  # MX/SPF/DKIM/DMARC records added in a follow-up apply once the
  # SMTP provider (Yandex Mail for Domain) is set up — they need the
  # DKIM selector value from Yandex 360 admin. See
  # docs/ops-checklists/yandex-mail-smtp.md and
  # docs/dns-records-template.txt.
}

# ── DNS zone (qleex.ru — redirect-only) ──────────────────────────────
# Legacy / typosquat-protection domain. Points the same A records at
# the VM but Nginx returns 301 → https://qleex.com on every request.
# We still issue a TLS cert for qleex.ru / www.qleex.ru so the redirect
# works for HTTPS visitors too — handled in deploy/nginx/qleex.conf.hardened.
# Registrar must delegate NS to YC for this zone, same as qleex.com.
module "dns_zone_ru" {
  source = "../../modules/dns"

  zone_name   = var.ru_domain
  folder_id   = var.folder_id
  create_zone = true
  labels      = local.labels

  a_records = {
    "@"   = { ttl = 300, values = [module.vm.external_ip] }
    "www" = { ttl = 300, values = [module.vm.external_ip] }
  }
}

# ── VM ───────────────────────────────────────────────────────────────
# Single-VM mode: backend, frontend, Postgres, Redis, Nginx, monitoring
# all run in docker-compose on this one host.
#
# Sizing (Option B, decided 2026-05-05): 4 vCPU at 50% guaranteed
# (burstable up to 100% via CPU credits) + 8 GB + 80 GB SSD.
#
# Working-set memory budget for 1000 concurrent users:
#   Backend (Spring Boot JVM)      2.5 GB
#   Frontend (Next.js SSR)         0.7 GB
#   Postgres 18                    1.5 GB
#   Redis 7                        0.2 GB
#   Nginx                          0.03 GB
#   Monitoring (Prom+Loki+Grafana) 0.7 GB
#   Ubuntu + Docker overhead       0.5 GB
#   ─────────────────────────────────────
#   Sum                            6.1 GB
#   FS cache + spikes buffer      +1.5 GB
#   Total                         ~8 GB ← matches `memory_gb`.
#
# When to upgrade: CPU steal time visible in Grafana (burst credits
# exhausted under sustained load) or PG data > 30 GB (S3 → managed
# PG migration).
module "vm" {
  source = "../../modules/vm"

  environment = "prod"
  folder_id   = var.folder_id
  zone        = var.zone
  subnet_id   = module.vpc.subnet_id
  network_id  = module.vpc.network_id

  ssh_public_key  = var.ssh_public_key
  admin_ssh_cidrs = var.admin_ssh_cidrs

  cpu_cores     = 4
  memory_gb     = 8
  core_fraction = 50 # burstable — matches Option B
  disk_size_gb  = 80

  # ONLY app-env: VM must not see the bootstrap-deployer Lockbox
  # (those keys are for state/CI, not runtime).
  lockbox_secret_ids = {
    "app-env" = module.app_env.secret_id
  }

  labels = local.labels
}

# ── Outputs ──────────────────────────────────────────────────────────
output "vm_external_ip" {
  description = "VM's public IP — point DNS A records here (Terraform already does this for qleex.com via dns_zone module)."
  value       = module.vm.external_ip
}

output "vm_internal_ip" {
  description = "Private VPC IP."
  value       = module.vm.internal_ip
}

output "media_bucket_name" {
  description = "Backend S3_BUCKET env var."
  value       = module.media_bucket.bucket_name
}

output "cold_backup_bucket_name" {
  description = "Cold backup target — fed to deploy/scripts/backup-cold.sh."
  value       = module.cold_backup_bucket.bucket_name
}

output "app_env_secret_id" {
  description = "Lockbox secret ID — populate via `yc lockbox version add --id <this>`."
  value       = module.app_env.secret_id
}

output "app_env_secret_name" {
  description = "Lockbox secret name."
  value       = module.app_env.secret_name
}

output "dns_zone_nameservers" {
  description = "Set these as NS records at BOTH domain registrars (qleex.com + qleex.ru) to delegate DNS to Yandex Cloud DNS. YC zones share the same nameservers."
  value       = module.dns_zone.name_servers
}
