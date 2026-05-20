# KMS symmetric key — Lockbox encrypts secret payloads with it. Separate
# key per environment so prod and staging keys never share blast radius.
resource "yandex_kms_symmetric_key" "this" {
  name              = coalesce(var.kms_key_name, "qleex-${var.environment}-kms")
  description       = "KMS key for Lockbox — Qleex ${var.environment}."
  default_algorithm = "AES_256"
  rotation_period   = "8760h" # 365 days

  labels = var.labels
}

resource "yandex_lockbox_secret" "this" {
  name        = "qleex-${var.environment}-${var.name}"
  description = var.description
  folder_id   = var.folder_id
  kms_key_id  = yandex_kms_symmetric_key.this.id

  labels = var.labels
}

# Initial version with caller-supplied entries. The fetch-secrets script
# (W6.7) reads these by key. Entries are marked sensitive so they don't
# leak into plan output.
resource "yandex_lockbox_secret_version" "this" {
  secret_id = yandex_lockbox_secret.this.id

  dynamic "entries" {
    for_each = var.entries
    content {
      key        = entries.key
      text_value = entries.value
    }
  }
}
