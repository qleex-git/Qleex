output "bucket_name" {
  description = "Bucket name — feeds backend S3_BUCKET env var."
  value       = yandex_storage_bucket.this.bucket
}

output "endpoint" {
  description = "S3 endpoint for this bucket."
  value       = "https://storage.yandexcloud.net"
}

output "access_key" {
  description = "Static S3 access key. Push to Lockbox, never log."
  value       = yandex_iam_service_account_static_access_key.bucket.access_key
  sensitive   = true
}

output "secret_key" {
  description = "Static S3 secret key. Push to Lockbox, never log."
  value       = yandex_iam_service_account_static_access_key.bucket.secret_key
  sensitive   = true
}

output "service_account_id" {
  description = "Owning service account — useful for cross-account IAM."
  value       = yandex_iam_service_account.bucket.id
}
