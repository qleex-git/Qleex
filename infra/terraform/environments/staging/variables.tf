variable "cloud_id" {
  description = "Yandex Cloud ID."
  type        = string
}

variable "folder_id" {
  description = "Yandex Cloud folder ID."
  type        = string
}

variable "zone" {
  description = "Default availability zone."
  type        = string
  default     = "ru-central1-a"

  validation {
    condition     = contains(["ru-central1-a", "ru-central1-b", "ru-central1-d"], var.zone)
    error_message = "zone must be one of ru-central1-a, ru-central1-b, ru-central1-d."
  }
}

variable "environment" {
  description = "Locked to 'staging' for this root."
  type        = string
  default     = "staging"

  validation {
    condition     = var.environment == "staging"
    error_message = "Use environments/prod for prod, not this root."
  }
}

variable "subnet_cidr" {
  description = "Staging subnet CIDR — kept distinct from prod (10.10.0.0/24) to ease future peering."
  type        = string
  default     = "10.20.0.0/24"
}

variable "ssh_public_key" {
  description = "SSH public key (single line) loaded for the 'ubuntu' user. Operator's key, not a shared one."
  type        = string
}

variable "admin_ssh_cidrs" {
  description = "CIDRs allowed to SSH on port 22. Defaults open for first apply; tighten via terraform.tfvars."
  type        = list(string)
  default     = ["0.0.0.0/0"]
}

variable "external_secrets" {
  description = <<-EOT
    Operator-supplied secrets merged into the app-env Lockbox bundle.
    Examples: TELEGRAM_CLIENT_BOT_TOKEN, TELEGRAM_MASTER_BOT_TOKEN,
    TBANK_TERMINAL_KEY, TBANK_PASSWORD, SMTP_PASSWORD, SENTRY_DSN,
    GOOGLE_CLIENT_ID, APPLE_CLIENT_ID, DADATA_TOKEN.

    Default {} produces a Lockbox with only auto-generated entries
    (JWT_SECRET, OTP_PEPPER, DB/Redis/S3 creds). Operator fills via
    terraform.tfvars (gitignored).
  EOT
  type        = map(string)
  default     = {}
  sensitive   = true
}
