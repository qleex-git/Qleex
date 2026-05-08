variable "environment" {
  description = "prod or staging."
  type        = string
}

variable "folder_id" {
  description = "Yandex folder where the bucket + SA live."
  type        = string
}

variable "purpose" {
  description = "Bucket purpose suffix: 'media', 'tfstate', 'backups', etc. Combined with environment to form the bucket name."
  type        = string

  validation {
    condition     = can(regex("^[a-z0-9-]{2,32}$", var.purpose))
    error_message = "purpose must be 2-32 chars, lowercase alphanumeric and hyphens."
  }
}

variable "public_read" {
  description = "If true, the bucket allows anonymous GET. Use for media; never for tfstate/backups."
  type        = bool
  default     = false
}

variable "cors_origins" {
  description = "Allowed origins for CORS. Empty list disables CORS."
  type        = list(string)
  default     = []
}

variable "lifecycle_expiration_days" {
  description = "If > 0, objects expire after N days. Use for ephemeral buckets like CI artefacts."
  type        = number
  default     = 0
}

variable "versioning" {
  description = "Enable S3 versioning. Mandatory for tfstate; optional for media."
  type        = bool
  default     = false
}

variable "max_size_bytes" {
  description = "Bucket quota. 0 = unlimited. 100 GiB = 107374182400."
  type        = number
  default     = 0
}

variable "orphan_prefixes" {
  description = <<EOT
Per-prefix lifecycle rules for orphan cleanup (W12.D #11). Each entry
emits a separate lifecycle rule that expires objects under that prefix
after the given number of days. Use for media subfolders (e.g.
"portfolio/orphans/", "uploads/temp/") that should self-clean if the
backend's reference-tracking job misses them.
EOT
  type = map(object({
    days = number
  }))
  default = {}
}

variable "enforce_signed_writes" {
  description = <<EOT
If true (default), the bucket policy explicitly denies anonymous
s3:PutObject / DeleteObject / AbortMultipartUpload — anonymous access
is read-only even when public_read = true. Owner SA retains full
access via the IAM binding above.
EOT
  type        = bool
  default     = true
}
