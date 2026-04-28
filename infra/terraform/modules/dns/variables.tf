variable "zone_name" {
  description = "Apex domain without trailing dot, e.g. 'qleex.com' or 'staging.qleex.com'."
  type        = string

  validation {
    condition     = can(regex("^[a-z0-9.-]+\\.[a-z]{2,}$", var.zone_name))
    error_message = "zone_name must be a domain name without trailing dot."
  }
}

variable "folder_id" {
  description = "Folder for the zone. Ignored when create_zone=false."
  type        = string
  default     = null
}

variable "create_zone" {
  description = "If true, create the zone. If false, attach records to an existing zone (existing_zone_id required)."
  type        = bool
  default     = true
}

variable "existing_zone_id" {
  description = "Existing zone ID. Required when create_zone=false."
  type        = string
  default     = null
}

variable "a_records" {
  description = "Map of A records. Key is the relative name ('@' for apex). Each value: {ttl, values=[ip,...]}."
  type = map(object({
    ttl    = number
    values = list(string)
  }))
  default = {}
}

variable "cname_records" {
  description = "Map of CNAME records. Key is the relative name; values must end in '.'."
  type = map(object({
    ttl    = number
    values = list(string)
  }))
  default = {}
}

variable "txt_records" {
  description = "Map of TXT records. SPF/DKIM/DMARC live here. Each value string is auto-quoted."
  type = map(object({
    ttl    = number
    values = list(string)
  }))
  default = {}
}

variable "mx_records" {
  description = "Map of MX records. Each value string must include preference: '10 mx.yandex.ru.'"
  type = map(object({
    ttl    = number
    values = list(string)
  }))
  default = {}
}

variable "labels" {
  description = "Labels for the zone resource."
  type        = map(string)
  default     = {}
}
