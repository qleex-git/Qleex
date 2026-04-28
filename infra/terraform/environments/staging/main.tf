provider "yandex" {
  cloud_id  = var.cloud_id
  folder_id = var.folder_id
  zone      = var.zone
}

data "yandex_resourcemanager_folder" "this" {
  folder_id = var.folder_id
}

output "folder_name" {
  description = "Resolved folder name — confirms the provider is wired."
  value       = data.yandex_resourcemanager_folder.this.name
}
