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

# Sanity probe — every successful plan returns the configured folder. Lets
# us catch credential drift before any real resource is created.
data "yandex_resourcemanager_folder" "this" {
  folder_id = var.folder_id
}

output "folder_name" {
  description = "Resolved folder name — confirms the provider is wired."
  value       = data.yandex_resourcemanager_folder.this.name
}
