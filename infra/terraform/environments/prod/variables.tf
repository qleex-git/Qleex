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

variable "domain" {
  description = "Apex domain managed by this stack (no trailing dot). Yandex Cloud DNS zone is created for it; registrar must point NS records to module.dns_zone.name_servers after first apply."
  type        = string
  default     = "qleex.com"
}

variable "ru_domain" {
  description = "Legacy / typosquat-protection domain. Yandex Cloud DNS zone created and points at the same VM; Nginx returns 301 → https://qleex.com$request_uri for every request."
  type        = string
  default     = "qleex.ru"
}

variable "ssh_public_key" {
  description = "SSH public key for the 'ubuntu' user on the VM. Single line, including 'ssh-ed25519 ...' prefix. Generate with `ssh-keygen -t ed25519 -C qleex-prod` if you don't have one."
  type        = string
}

variable "admin_ssh_cidrs" {
  description = "CIDRs allowed to reach VM port 22. Lock down to home/office/VPN IPs in prod; 0.0.0.0/0 default is a temporary launch concession that should be tightened within the first week."
  type        = list(string)
  default     = ["0.0.0.0/0"]
}

variable "media_cors_origins" {
  description = "CORS allowed origins for the media bucket. Must include every host from which the frontend serves master photos."
  type        = list(string)
  default = [
    "https://qleex.com",
    "https://www.qleex.com",
    "https://master.qleex.com",
    "https://admin.qleex.com",
    "https://support.qleex.com",
  ]
}
