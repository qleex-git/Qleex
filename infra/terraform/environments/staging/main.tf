provider "yandex" {
  cloud_id  = var.cloud_id
  folder_id = var.folder_id
  zone      = var.zone
}

locals {
  labels = {
    environment = var.environment
    managed_by  = "opentofu"
    project     = "qleex"
  }
}

# Sanity probe — credential drift surfaces here before any real resource
# is created.
data "yandex_resourcemanager_folder" "this" {
  folder_id = var.folder_id
}
