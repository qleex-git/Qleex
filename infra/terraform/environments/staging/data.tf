module "pg" {
  source = "../../modules/pg"

  environment = var.environment
  folder_id   = var.folder_id
  network_id  = module.vpc.network_id
  subnet_id   = module.vpc.subnet_id
  zone        = module.vpc.subnet_zone

  app_security_group_id = module.vm.security_group_id

  # Smallest preset — staging traffic is operator + smoke tests, not real users.
  resource_preset_id = "s3-c2-m4" # 2 vCPU / 4 GB
  disk_size_gb       = 20

  labels = local.labels
}

module "redis" {
  source = "../../modules/redis"

  environment = var.environment
  folder_id   = var.folder_id
  network_id  = module.vpc.network_id
  subnet_id   = module.vpc.subnet_id
  zone        = module.vpc.subnet_zone

  app_security_group_id = module.vm.security_group_id

  resource_preset_id = "hm3-c2-m4" # 2 vCPU / 4 GB
  disk_size_gb       = 16
  tls_enabled        = false # plain 6379 — staging-only, debug-friendly with redis-cli
  persistence_mode   = "OFF" # cache-only, no AOF; faster + cheaper, fine for staging

  labels = local.labels
}

module "media_bucket" {
  source = "../../modules/s3"

  environment = var.environment
  folder_id   = var.folder_id
  purpose     = "media"
  public_read = true

  cors_origins = [
    "https://staging.qleex.com",
    "https://master.staging.qleex.com",
    "https://admin.staging.qleex.com",
  ]
}
