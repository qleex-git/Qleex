variable "environment" {
  description = "prod or staging — toggles environment class + backup retention."
  type        = string

  validation {
    condition     = contains(["prod", "staging"], var.environment)
    error_message = "environment must be prod or staging."
  }
}

variable "folder_id" {
  description = "Yandex folder for the cluster."
  type        = string
}

variable "network_id" {
  description = "VPC network ID from the vpc module."
  type        = string
}

variable "subnet_id" {
  description = "Subnet ID for the PG host."
  type        = string
}

variable "zone" {
  description = "Availability zone for the host (must match subnet zone)."
  type        = string
}

variable "app_security_group_id" {
  description = "VM security group ID — only this SG can reach port 6432."
  type        = string
}

variable "pg_version" {
  description = "PostgreSQL major version. CLAUDE.md targets 18 for parity with local docker-compose."
  type        = string
  default     = "18"
}

variable "resource_preset_id" {
  description = "Compute preset. s3-c2-m8 = 2 vCPU / 8 GB / Intel Cascade Lake — fits MVP. See https://yandex.cloud/docs/managed-postgresql/concepts/instance-types"
  type        = string
  default     = "s3-c2-m8"
}

variable "disk_size_gb" {
  description = "Disk size in GiB. 50 GB covers ~5M bookings + audit log; bump before hitting 80%."
  type        = number
  default     = 50
}

variable "database_name" {
  description = "Application database name."
  type        = string
  default     = "qleex"
}

variable "database_user" {
  description = "Application DB user. Owns var.database_name; cannot create roles or other DBs."
  type        = string
  default     = "qleex"
}

variable "postgresql_config" {
  description = "Per-cluster postgresql.conf overrides. Empty = Yandex defaults."
  type        = map(string)
  default     = {}
}

variable "labels" {
  description = "Labels applied to the cluster + SG."
  type        = map(string)
  default     = {}
}
