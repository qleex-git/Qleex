variable "cloud_id" {
  description = "Yandex Cloud ID."
  type        = string
}

variable "folder_id" {
  description = "Yandex Cloud folder for the state bucket + deployer SA."
  type        = string
}

variable "zone" {
  description = "Default availability zone (irrelevant for bucket; used by provider)."
  type        = string
  default     = "ru-central1-a"
}
