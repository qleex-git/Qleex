terraform {
  required_version = ">= 1.10.0, < 2.0.0"

  required_providers {
    yandex = {
      source  = "yandex-cloud/yandex"
      version = "~> 0.135"
    }
  }

  # First apply runs with LOCAL state (the bucket doesn't exist yet —
  # chicken-and-egg). After the bucket is created, uncomment this block
  # and run `tofu init -migrate-state` to push the bootstrap state into
  # the bucket it just created. From then on bootstrap state lives next
  # to environment state under bootstrap/terraform.tfstate.
  #
  # backend "s3" {
  #   bucket   = "qleex-prod-tfstate"  # bucket name produced by the s3 module: qleex-${env}-${purpose}
  #   key      = "bootstrap/terraform.tfstate"
  #   region   = "ru-central1"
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
