output "identity_id" {
  description = "Postbox sender-domain identity ID. Use with `yc postbox email-identity get` for verification status."
  value       = yandex_postbox_email_identity.this.id
}

output "sender_domain" {
  description = "Verified sender domain (echoed for downstream module wiring)."
  value       = var.sender_domain
}

output "configuration_set_tracked" {
  description = "Configuration set name to use when ANALYTICS consent is FULL. Echoes through to app.email.postbox.configuration-sets.tracked."
  value       = yandex_postbox_configuration_set.tracked.name
}

output "configuration_set_untracked" {
  description = "Configuration set name to use when ANALYTICS consent is REDUCED or OFF. Echoes through to app.email.postbox.configuration-sets.untracked."
  value       = yandex_postbox_configuration_set.untracked.name
}

output "backend_access_key_id" {
  description = "Static access key ID — backend POSTBOX_ACCESS_KEY env var."
  value       = yandex_iam_service_account_static_access_key.backend_postbox.access_key
  sensitive   = true
}

output "backend_secret_key" {
  description = "Static secret key — backend POSTBOX_SECRET_KEY env var. Stored in Lockbox by the consumer environment."
  value       = yandex_iam_service_account_static_access_key.backend_postbox.secret_key
  sensitive   = true
}

output "logging_group_id" {
  description = "Cloud Logging group ID — feeds the Postbox bridge function. Useful for ad-hoc `yc logging read --group-id ...` debugging."
  value       = yandex_logging_group.postbox_events.id
}

output "bridge_function_id" {
  description = "Cloud Function ID for the Postbox webhook bridge."
  value       = yandex_function.bridge.id
}

# DKIM CNAMEs are surfaced via the email-identity resource. Postbox returns
# three records (selector1, selector2, selector3). The consumer environment
# maps these into yandex_dns_recordset entries.
output "dkim_records" {
  description = "DKIM CNAMEs Postbox issued for the sender domain. Publish all three; rotation is automatic (Easy DKIM)."
  value       = yandex_postbox_email_identity.this.dkim_records
}
