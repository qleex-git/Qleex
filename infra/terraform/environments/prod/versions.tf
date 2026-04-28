terraform {
  required_version = ">= 1.10.0, < 2.0.0"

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

  # Backend wired in W6.3 (Object Storage + Lockbox locking). Until then
  # state is local — see infra/terraform/README.md for the bootstrap flow.
  # backend "s3" {}
}
