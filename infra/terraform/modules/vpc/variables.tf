variable "environment" {
  description = "prod or staging — used in resource names."
  type        = string
}

variable "zone" {
  description = "Availability zone for the primary subnet."
  type        = string
}

variable "subnet_cidr" {
  description = "IPv4 CIDR for the primary subnet. /24 fits ~250 hosts."
  type        = string
  default     = "10.10.0.0/24"

  validation {
    condition     = can(cidrhost(var.subnet_cidr, 0))
    error_message = "subnet_cidr must be a valid IPv4 CIDR."
  }
}

variable "labels" {
  description = "Labels applied to every VPC resource."
  type        = map(string)
  default     = {}
}
