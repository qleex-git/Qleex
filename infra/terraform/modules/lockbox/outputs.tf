output "secret_id" {
  description = "Lockbox secret ID — use with `yc lockbox payload get --id <id>` from the VM."
  value       = yandex_lockbox_secret.this.id
}

output "secret_name" {
  description = "Lockbox secret name."
  value       = yandex_lockbox_secret.this.name
}

output "kms_key_id" {
  description = "KMS key ID — useful for cross-module IAM grants."
  value       = yandex_kms_symmetric_key.this.id
}
