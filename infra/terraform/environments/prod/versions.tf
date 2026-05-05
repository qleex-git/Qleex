terraform {
  required_version = ">= 1.10.0, < 2.0.0"

  required_providers {
    yandex = {
      # See bootstrap/versions.tf for why this is pinned to terraform.io.
      source  = "registry.terraform.io/yandex-cloud/yandex"
      version = "~> 0.135"
    }
    random = {
      source  = "registry.terraform.io/hashicorp/random"
      version = "~> 3.6"
    }
  }

  # Backend = local while the Yandex Object Storage access quirk is
  # open (see bootstrap/main.tf comment on enforce_signed_writes).
  # Bucket SA's own keys + folder storage.admin + explicit ACL grant
  # all 403 on PutObject, blocking remote state writes. State lives
  # at environments/prod/terraform.tfstate locally; back up off-host.
  # Re-enable below when the access bug is resolved with Yandex support.
  #
  # backend "s3" {
  #   bucket = "qleex-prod-tfstate"
  #   key    = "environments/prod/terraform.tfstate"
  #   region = "ru-central1"
  #
  #   endpoints = {
  #     s3 = "https://storage.yandexcloud.net"
  #   }
  #
  #   skip_region_validation      = true
  #   skip_credentials_validation = true
  #   skip_requesting_account_id  = true
  #   skip_metadata_api_check     = true
  #   skip_s3_checksum            = true
  #
  #   use_lockfile = true
  # }
}
