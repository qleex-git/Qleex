terraform {
  required_version = ">= 1.10.0"
  required_providers {
    yandex = {
      source  = "yandex-cloud/yandex"
      version = "~> 0.135"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.6"
    }
  }
}
