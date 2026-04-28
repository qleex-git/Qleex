# module: s3

Yandex Object Storage bucket + dedicated service account + static
access keys. Each call to this module creates one bucket; intended uses:

| purpose         | public_read | versioning | lifecycle |
|-----------------|-------------|------------|-----------|
| `media`         | true        | false      | 0         |
| `tfstate`       | false       | true       | 0         |
| `backups`       | false       | true       | 0         |
| `ci-artefacts`  | false       | false      | 30        |

## Usage

```hcl
module "media_bucket" {
  source        = "../../modules/s3"
  environment   = "prod"
  folder_id     = var.folder_id
  purpose       = "media"
  public_read   = true
  cors_origins  = ["https://qleex.com", "https://master.qleex.com"]
}

# In Lockbox:
# resource "yandex_lockbox_secret_version" "s3" {
#   secret_id = module.lockbox.s3_secret_id
#   entries {
#     key        = "S3_ACCESS_KEY"
#     text_value = module.media_bucket.access_key
#   }
#   entries {
#     key        = "S3_SECRET_KEY"
#     text_value = module.media_bucket.secret_key
#   }
# }
```

## Notes

- `access_key`/`secret_key` outputs are marked sensitive. Never plain-text
  them into env files; pipe to Lockbox (W6.3).
- Each bucket gets its own SA so blast radius of a leaked key is one
  bucket, not the whole project.
- `depends_on` on the IAM binding is intentional — without it, the
  bucket create races IAM propagation and 403s on first apply.
