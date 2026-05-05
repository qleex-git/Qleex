terraform {
  required_version = ">= 1.10.0, < 2.0.0"

  required_providers {
    yandex = {
      # Pinned to terraform.io (vs opentofu.org default) because Yandex
      # only publishes there; the opentofu registry's auto-proxy is
      # GeoIP-blocked from RU/BY anyway, so tofu users in those regions
      # need the explicit source. terraform users are unaffected.
      source  = "registry.terraform.io/yandex-cloud/yandex"
      version = "~> 0.135"
    }
  }

  # Backend temporarily local while we remove the bucket policy that was
  # blocking state writes (see bootstrap/main.tf comment on
  # enforce_signed_writes). Re-enable backend "s3" after bucket policy
  # removal + tofu init -migrate-state.
  #
  # backend "s3" {
  #   bucket = "qleex-prod-tfstate"
  #   key    = "bootstrap/terraform.tfstate"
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
