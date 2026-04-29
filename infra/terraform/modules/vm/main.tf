# Service account for the VM — pulls specific Lockbox secrets, pushes
# logs/metrics. Lockbox access is per-secret, NOT folder-level: a
# compromised VM must not be able to read the bootstrap deployer keys
# or other envs' app-env bundles.
resource "yandex_iam_service_account" "vm" {
  name        = "qleex-${var.environment}-vm-sa"
  description = "Compute SA for the qleex-${var.environment} app VM."
  folder_id   = var.folder_id
}

# Per-secret lockbox.payloadViewer bindings. Caller passes the secret
# IDs the VM is allowed to read (typically just the env's app-env
# bundle). Folder-level binding is intentionally avoided — see security
# review F3.
resource "yandex_lockbox_secret_iam_member" "vm_lockbox" {
  for_each = toset(var.lockbox_secret_ids)

  secret_id = each.value
  role      = "lockbox.payloadViewer"
  member    = "serviceAccount:${yandex_iam_service_account.vm.id}"
}

resource "yandex_resourcemanager_folder_iam_member" "vm_metrics" {
  folder_id = var.folder_id
  role      = "monitoring.editor"
  member    = "serviceAccount:${yandex_iam_service_account.vm.id}"
}

resource "yandex_resourcemanager_folder_iam_member" "vm_logs" {
  folder_id = var.folder_id
  role      = "logging.writer"
  member    = "serviceAccount:${yandex_iam_service_account.vm.id}"
}

# Fetch latest Ubuntu 24.04 LTS from Yandex's curated images.
data "yandex_compute_image" "ubuntu" {
  family = "ubuntu-2404-lts"
}

resource "yandex_vpc_security_group" "this" {
  name        = "qleex-${var.environment}-vm-sg"
  description = "App VM perimeter — 80/443 public, 22 from admin IPs only."
  network_id  = var.network_id
  labels      = var.labels

  ingress {
    description    = "HTTP (Let's Encrypt + redirect to 443)"
    protocol       = "TCP"
    port           = 80
    v4_cidr_blocks = ["0.0.0.0/0"]
  }

  ingress {
    description    = "HTTPS"
    protocol       = "TCP"
    port           = 443
    v4_cidr_blocks = ["0.0.0.0/0"]
  }

  ingress {
    description    = "SSH (admin IPs only)"
    protocol       = "TCP"
    port           = 22
    v4_cidr_blocks = var.admin_ssh_cidrs
  }

  egress {
    description    = "all outbound"
    protocol       = "ANY"
    v4_cidr_blocks = ["0.0.0.0/0"]
    from_port      = 0
    to_port        = 65535
  }
}

resource "yandex_compute_disk" "boot" {
  name     = "qleex-${var.environment}-vm-boot"
  type     = "network-ssd"
  zone     = var.zone
  size     = var.disk_size_gb
  image_id = data.yandex_compute_image.ubuntu.id
  labels   = var.labels
}

resource "yandex_compute_instance" "this" {
  name        = "qleex-${var.environment}-vm"
  description = "Qleex application host (${var.environment})."
  zone        = var.zone
  hostname    = "qleex-${var.environment}"
  folder_id   = var.folder_id
  labels      = var.labels

  service_account_id = yandex_iam_service_account.vm.id

  platform_id = var.platform_id

  resources {
    cores         = var.cpu_cores
    memory        = var.memory_gb
    core_fraction = var.core_fraction
  }

  boot_disk {
    disk_id     = yandex_compute_disk.boot.id
    auto_delete = false # keep the disk if the VM is replaced
  }

  network_interface {
    subnet_id          = var.subnet_id
    nat                = true
    security_group_ids = [yandex_vpc_security_group.this.id]
  }

  metadata = {
    user-data          = var.cloud_init
    ssh-keys           = "ubuntu:${var.ssh_public_key}"
    serial-port-enable = "1"
  }

  scheduling_policy {
    preemptible = var.preemptible
  }

  # Letting Terraform recreate boot disk would lose all state outside of
  # the data volume. Force a manual decision instead.
  lifecycle {
    ignore_changes = [boot_disk[0].initialize_params]
  }
}
