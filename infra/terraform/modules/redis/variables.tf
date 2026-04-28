variable "environment" {
  description = "prod or staging."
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
  description = "Subnet ID for the Redis host."
  type        = string
}

variable "zone" {
  description = "Availability zone (must match subnet zone)."
  type        = string
}

variable "app_security_group_id" {
  description = "VM security group ID — only this SG can reach 6379/6380."
  type        = string
}

variable "redis_version" {
  description = "Redis version. Bump in lock-step with the local docker-compose pin."
  type        = string
  default     = "7.4"
}

variable "resource_preset_id" {
  description = "Compute preset. hm3-c2-m4 = 2 vCPU / 4 GB, fits MVP cache + rate-limit."
  type        = string
  default     = "hm3-c2-m4"
}

variable "disk_size_gb" {
  description = "Disk size GiB. Used for AOF persistence; 16 GB is plenty for cache."
  type        = number
  default     = 16
}

variable "maxmemory_policy" {
  description = "Eviction policy. allkeys-lru is right for a cache; volatile-lru if you mix cache + persistent keys."
  type        = string
  default     = "ALLKEYS_LRU"
}

variable "persistence_mode" {
  description = "ON enables AOF — needed for Bucket4j rate-limit so token buckets survive restart. OFF saves disk."
  type        = string
  default     = "ON"
}

variable "tls_enabled" {
  description = "Enable TLS on port 6380. Use in prod; staging can stay plain to simplify debugging."
  type        = bool
  default     = false
}

variable "labels" {
  description = "Labels applied to the cluster + SG."
  type        = map(string)
  default     = {}
}
