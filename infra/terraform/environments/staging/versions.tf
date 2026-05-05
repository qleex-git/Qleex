terraform {
  required_version = ">= 1.10.0, < 2.0.0"

  required_providers {
    yandex = {
      source  = "registry.terraform.io/yandex-cloud/yandex"
      version = "~> 0.135"
    }
    random = {
      source  = "registry.terraform.io/hashicorp/random"
      version = "~> 3.6"
    }
  }

  # Same bucket as prod, different key. Object-level isolation is enough
  # — both envs are operated by the same deployer SA today. If/when a
  # staging-only deployer is introduced, switch to a per-env bucket.
  backend "s3" {
    bucket = "qleex-prod-tfstate"
    key    = "environments/staging/terraform.tfstate"
    region = "ru-central1"

    endpoints = {
      s3 = "https://storage.yandexcloud.net"
    }

    skip_region_validation      = true
    skip_credentials_validation = true
    skip_requesting_account_id  = true
    skip_metadata_api_check     = true
    skip_s3_checksum            = true

    use_lockfile = true
  }
}
