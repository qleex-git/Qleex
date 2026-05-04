# module: s3

Yandex Object Storage bucket + dedicated service account + static
access keys. Each call to this module creates one bucket; intended uses:

| purpose         | public_read | versioning | lifecycle | orphan prefix         |
|-----------------|-------------|------------|-----------|------------------------|
| `media`         | true        | false      | 0         | `portfolio/orphans/`=7d |
| `tfstate`       | false       | true       | 0         | —                      |
| `backups`       | false       | true       | 0         | —                      |
| `ci-artefacts`  | false       | false      | 30        | —                      |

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

## Bucket policy (W12.D #11)

`enforce_signed_writes = true` (default) attaches a `yandex_storage_bucket_policy`
that:

1. **Denies anonymous PUT/DELETE/AbortMultipartUpload/PutObjectAcl** on every
   bucket — defence-in-depth on top of `anonymous_access_flags.read = false`
   for non-public buckets.
2. **Denies anonymous `s3:ListBucket`** — prevents directory fingerprinting
   on public-read buckets.
3. **Allows anonymous `s3:GetObject`** only when `public_read = true` (media
   buckets); never for tfstate/backups.

The owner SA bypasses the deny rules via `aws:userid` match. Generated
signed URLs (presigned PUTs from the backend) carry the SA's credentials,
so legitimate writes still work.

Set `enforce_signed_writes = false` only for legacy buckets where an
external system also writes via shared anonymous credentials.

## Orphan-prefix lifecycle (W12.D #11)

```hcl
module "media_bucket" {
  source = "../../modules/s3"
  # ...
  orphan_prefixes = {
    "portfolio/orphans/" = { days = 7 }
    "uploads/temp/"      = { days = 1 }
  }
}
```

Emits one lifecycle rule per prefix. Use this when the backend has a
reference-tracking GC for a user-facing folder (`portfolio/`) and a
spillover folder (`portfolio/orphans/`) where unreferenced objects are
parked before deletion. Bucket-wide `lifecycle_expiration_days` still
applies independently if set.
