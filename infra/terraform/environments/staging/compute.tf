module "vm" {
  source = "../../modules/vm"

  environment = var.environment
  folder_id   = var.folder_id
  zone        = module.vpc.subnet_zone
  network_id  = module.vpc.network_id
  subnet_id   = module.vpc.subnet_id

  ssh_public_key  = var.ssh_public_key
  admin_ssh_cidrs = var.admin_ssh_cidrs

  # Staging sizing — half of prod's Single-VM MVP preset, burstable, preemptible.
  cpu_cores     = 2
  memory_gb     = 4
  core_fraction = 50  # cheaper, throttles under sustained load (acceptable for staging)
  disk_size_gb  = 40
  preemptible   = true

  cloud_init = file("${path.module}/../../../cloud-init/vm-bootstrap.yaml")

  labels = local.labels
}
