variable "environment" {
  description = "prod or staging."
  type        = string

  validation {
    condition     = contains(["prod", "staging"], var.environment)
    error_message = "environment must be prod or staging."
  }
}

variable "folder_id" {
  description = "Yandex folder for the VM + SA."
  type        = string
}

variable "zone" {
  description = "Availability zone for the VM."
  type        = string
}

variable "subnet_id" {
  description = "Subnet ID from the vpc module."
  type        = string
}

variable "network_id" {
  description = "Network ID from the vpc module — for security group."
  type        = string
}

variable "lockbox_secret_ids" {
  description = "Lockbox secrets the VM SA is allowed to read, keyed by stable label (e.g. \"app-env\"). Per-secret binding, not folder-level — a compromised VM must not see secrets it doesn't need. Map (rather than list) so for_each keys are known at plan time even when values come from cross-module outputs."
  type        = map(string)
  default     = {}
}

variable "ssh_public_key" {
  description = "SSH public key (single line, including 'ssh-ed25519 ...'). Loaded for the 'ubuntu' user."
  type        = string
}

variable "admin_ssh_cidrs" {
  description = "CIDRs allowed to reach port 22. Lock down to office/VPN IPs; never 0.0.0.0/0 in prod."
  type        = list(string)
  default     = ["0.0.0.0/0"] # OPEN until W6.6 wires real values — flag in PR review
}

variable "platform_id" {
  description = "Compute platform. standard-v3 = Intel Ice Lake, the modern default."
  type        = string
  default     = "standard-v3"
}

variable "cpu_cores" {
  description = "vCPU count. Single-VM MVP preset is 4."
  type        = number
  default     = 4
}

variable "memory_gb" {
  description = "RAM in GiB. Single-VM MVP preset is 8."
  type        = number
  default     = 8
}

variable "core_fraction" {
  description = "Guaranteed CPU share. 100 = full core; 50 = burstable cheaper option for staging."
  type        = number
  default     = 100

  validation {
    condition     = contains([20, 50, 100], var.core_fraction)
    error_message = "core_fraction must be 20, 50, or 100."
  }
}

variable "disk_size_gb" {
  description = "Boot disk size GiB. 80 GB fits Postgres + Backend + Frontend + Redis + Nginx + headroom on Single-VM."
  type        = number
  default     = 80
}

variable "preemptible" {
  description = "If true, VM may be stopped at any time. Use staging only."
  type        = bool
  default     = false
}

variable "cloud_init" {
  description = "user-data script executed on first boot. Pass the full cloud-init YAML or a shell script."
  type        = string
  default     = "#cloud-config\npackage_update: true\n"
}

variable "labels" {
  description = "Labels applied to VM + disk + SG."
  type        = map(string)
  default     = {}
}
