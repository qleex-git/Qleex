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

  # Remote state in YOS — bucket created by `infra/terraform/bootstrap`.
  # Native S3 lockfile (use_lockfile=true) replaces DynamoDB locking;
  # supported in OpenTofu >= 1.10.
  #
  # Init: `tofu init` after exporting AWS_ACCESS_KEY_ID and
  # AWS_SECRET_ACCESS_KEY from `yc lockbox payload get
  # --name qleex-bootstrap-deployer` (see infra/terraform/README.md).
  backend "s3" {
    bucket = "qleex-prod-tfstate"
    key    = "environments/prod/terraform.tfstate"
    region = "ru-central1"

    endpoints = {
      s3 = "https://storage.yandexcloud.net"
    }

    # Yandex-specific skips — the s3 backend was written for AWS and
    # tries metadata/region/STS calls Yandex doesn't expose.
    skip_region_validation      = true
    skip_credentials_validation = true
    skip_requesting_account_id  = true
    skip_metadata_api_check     = true
    skip_s3_checksum            = true

    use_lockfile = true
  }
}
