variable "cloud_id" {
  description = "Yandex Cloud ID (b1g... — `yc config get cloud-id`)."
  type        = string
}

variable "folder_id" {
  description = "Yandex Cloud folder ID (b1g... — `yc config get folder-id`)."
  type        = string
}

variable "zone" {
  description = "Default availability zone for single-AZ resources (VM, Redis non-HA)."
  type        = string
  default     = "ru-central1-a"

  validation {
    condition     = contains(["ru-central1-a", "ru-central1-b", "ru-central1-d"], var.zone)
    error_message = "zone must be one of ru-central1-a, ru-central1-b, ru-central1-d (ru-central1-c was decommissioned 2024)."
  }
}

variable "environment" {
  description = "Environment label baked into resource names + tags."
  type        = string
  default     = "prod"

  validation {
    condition     = contains(["prod", "staging"], var.environment)
    error_message = "environment must be prod or staging."
  }
}
