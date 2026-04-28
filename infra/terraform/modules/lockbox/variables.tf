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
