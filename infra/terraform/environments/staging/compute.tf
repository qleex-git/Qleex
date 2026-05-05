module "vm" {
  source = "../../modules/vm"

  environment = var.environment
  folder_id   = var.folder_id
  zone        = module.vpc.subnet_zone
  network_id  = module.vpc.network_id
  subnet_id   = module.vpc.subnet_id

  ssh_public_key  = var.ssh_public_key
  admin_ssh_cidrs = var.admin_ssh_cidrs

  # Per-secret lockbox.payloadViewer binding — see modules/vm/main.tf
  # and security review F3. VM may only read the env's own app-env bundle.
  lockbox_secret_ids = {
    "app-env" = module.app_env.secret_id
  }

  # Staging sizing — half of prod's Single-VM MVP preset, burstable, preemptible.
  cpu_cores     = 2
  memory_gb     = 4
  core_fraction = 50  # cheaper, throttles under sustained load (acceptable for staging)
  disk_size_gb  = 40
  preemptible   = true

  cloud_init = file("${path.module}/../../../cloud-init/vm-bootstrap.yaml")

  labels = local.labels
}
