output "vm_external_ip" {
  description = "Public IP of the staging VM. Point staging DNS records here."
  value       = module.vm.external_ip
}

output "vm_internal_ip" {
  description = "Internal IP of the staging VM (within the VPC)."
  value       = module.vm.internal_ip
}

output "vm_service_account_id" {
  description = "Staging VM SA — has lockbox.payloadViewer + monitoring.editor + logging.writer."
  value       = module.vm.service_account_id
}

output "pg_host" {
  description = "Managed PG FQDN (internal, requires VPC access)."
  value       = module.pg.host_fqdn
}

output "redis_host" {
  description = "Managed Redis FQDN."
  value       = module.redis.host_fqdn
}

output "media_bucket" {
  description = "Staging media bucket name."
  value       = module.media_bucket.bucket_name
}

output "media_bucket_url" {
  description = "Public URL prefix for media (anonymous reads)."
  value       = "${module.media_bucket.endpoint}/${module.media_bucket.bucket_name}"
}

output "app_env_secret_id" {
  description = "Lockbox secret ID — consumed by fetch-secrets.sh on the VM."
  value       = module.app_env.secret_id
}

output "app_env_secret_name" {
  description = "Lockbox secret name. Use with: yc lockbox payload get --name <name>"
  value       = module.app_env.secret_name
}
