variable "environment" {
  description = "prod or staging."
  type        = string
}

variable "folder_id" {
  description = "Yandex folder for the secret + KMS key."
  type        = string
}

variable "name" {
  description = "Secret bundle name suffix: 'app-env', 'tbank', 'telegram-bots', etc."
  type        = string
}

variable "description" {
  description = "Human-readable description shown in the Yandex Console."
  type        = string
  default     = ""
}

variable "entries" {
  description = "Key→value map of secret entries. Values are sensitive — never log, never expose via non-sensitive output."
  type        = map(string)
  sensitive   = true
}

variable "labels" {
  description = "Labels applied to the KMS key + Lockbox secret."
  type        = map(string)
  default     = {}
}

variable "kms_key_name" {
  description = "KMS key name. Defaults to qleex-<env>-kms for backward-compat; pass an explicit unique value when a folder has more than one Lockbox bundle (collision: 2026-05-20 Postbox apply)."
  type        = string
  default     = null
}
