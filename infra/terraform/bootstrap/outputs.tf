output "tfstate_bucket" {
  description = "State bucket name — hardcode into env backend blocks."
  value       = module.tfstate_bucket.bucket_name
}

output "tfstate_endpoint" {
  description = "S3 endpoint for the state bucket."
  value       = module.tfstate_bucket.endpoint
}

output "deployer_lockbox_secret_id" {
  description = "Lockbox secret holding deployer keys. CI exports this as YC_LOCKBOX_DEPLOYER_ID."
  value       = module.deployer_lockbox.secret_id
}

output "deployer_lockbox_secret_name" {
  description = "Lockbox secret name — pass to `yc lockbox payload get --name`."
  value       = module.deployer_lockbox.secret_name
}

output "deployer_service_account_id" {
  description = "Deployer SA ID — surface in IAM audits."
  value       = yandex_iam_service_account.deployer.id
}
