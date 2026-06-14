# Service account that owns the bucket — its static-access-key is what
# the backend's S3 client uses to sign uploads/downloads.
resource "yandex_iam_service_account" "bucket" {
  name        = "qleex-${var.environment}-${var.purpose}-sa"
  description = "Owns the qleex-${var.environment}-${var.purpose} bucket."
  folder_id   = var.folder_id
}

resource "yandex_resourcemanager_folder_iam_member" "storage_editor" {
  folder_id = var.folder_id
  # storage.admin (not editor) because PutBucketVersioning, PutBucketPolicy
  # and a few other S3-API ops require bucket-admin scope; storage.editor
  # works for object-level CRUD but fails 403 on bucket-level config.
  # Verified empirically against Yandex Object Storage 2026-05.
  role   = "storage.admin"
  member = "serviceAccount:${yandex_iam_service_account.bucket.id}"
}

resource "yandex_iam_service_account_static_access_key" "bucket" {
  service_account_id = yandex_iam_service_account.bucket.id
  description        = "Static S3 keys for ${var.purpose} bucket."

  # Force bucket creation to wait for the role binding to propagate. Without
  # this the bucket creation can race with IAM and 403 on first apply.
  depends_on = [yandex_resourcemanager_folder_iam_member.storage_editor]
}

resource "yandex_storage_bucket" "this" {
  bucket     = "qleex-${var.environment}-${var.purpose}"
  folder_id  = var.folder_id
  access_key = yandex_iam_service_account_static_access_key.bucket.access_key
  secret_key = yandex_iam_service_account_static_access_key.bucket.secret_key

  max_size = var.max_size_bytes

  # Anonymous access via granular flags, NOT the canned `public-read` ACL.
  # Yandex's `public-read` ACL opens anonymous LIST as well as object READ — that
  # lets anyone enumerate every object key (incl. user-id paths). We want public
  # object READ (the frontend renders media directly) but NEVER bucket listing or
  # config read. Default bucket owner = this module's SA (storage.admin), which
  # handles all writes; anonymous writes are impossible (no write flag exists).
  anonymous_access_flags {
    read        = var.public_read
    list        = false
    config_read = false
  }

  dynamic "cors_rule" {
    for_each = length(var.cors_origins) > 0 ? [1] : []
    content {
      allowed_methods = ["GET", "PUT", "POST", "DELETE", "HEAD"]
      allowed_origins = var.cors_origins
      allowed_headers = ["*"]
      expose_headers  = ["ETag"]
      max_age_seconds = 3600
    }
  }

  dynamic "lifecycle_rule" {
    for_each = var.lifecycle_expiration_days > 0 ? [1] : []
    content {
      id      = "expire-${var.purpose}"
      enabled = true
      expiration {
        days = var.lifecycle_expiration_days
      }
    }
  }

  # Per-prefix orphan cleanup (W12.D #11). One lifecycle rule per
  # configured prefix — V27 / Yandex Object Storage applies them
  # independently of the bucket-wide rule above.
  dynamic "lifecycle_rule" {
    for_each = var.orphan_prefixes
    content {
      id      = "orphan-${replace(lifecycle_rule.key, "/", "-")}"
      enabled = true
      filter {
        prefix = lifecycle_rule.key
      }
      expiration {
        days = lifecycle_rule.value.days
      }
    }
  }

  versioning {
    enabled = var.versioning
  }

  anonymous_access_flags {
    read = var.public_read
    list = false
  }
}

# Bucket policy (W12.D #11). Even when `public_read = true`, anonymous
# writes are explicitly denied — the owner SA's static keys remain the
# only path to mutate the bucket. Defence-in-depth: anonymous_access_flags
# already forbids anonymous PUT, but a future flag-flip / Yandex-side
# default change cannot bypass an explicit Deny statement.
resource "yandex_storage_bucket_policy" "this" {
  count = var.enforce_signed_writes ? 1 : 0

  access_key = yandex_iam_service_account_static_access_key.bucket.access_key
  secret_key = yandex_iam_service_account_static_access_key.bucket.secret_key

  bucket = yandex_storage_bucket.this.bucket
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat(
      [
        {
          Sid       = "DenyAnonymousWrites"
          Effect    = "Deny"
          Principal = "*"
          Action = [
            "s3:PutObject",
            "s3:DeleteObject",
            "s3:AbortMultipartUpload",
            "s3:PutObjectAcl",
          ]
          Resource = "arn:aws:s3:::${yandex_storage_bucket.this.bucket}/*"
          Condition = {
            StringNotEquals = {
              "aws:userid" = yandex_iam_service_account.bucket.id
            }
          }
        },
        {
          Sid       = "DenyAnonymousList"
          Effect    = "Deny"
          Principal = "*"
          Action    = "s3:ListBucket"
          Resource  = "arn:aws:s3:::${yandex_storage_bucket.this.bucket}"
          Condition = {
            StringNotEquals = {
              "aws:userid" = yandex_iam_service_account.bucket.id
            }
          }
        },
      ],
      var.public_read ? [
        {
          Sid       = "AllowAnonymousRead"
          Effect    = "Allow"
          Principal = "*"
          Action    = "s3:GetObject"
          Resource  = "arn:aws:s3:::${yandex_storage_bucket.this.bucket}/*"
        },
      ] : []
    )
  })
}
