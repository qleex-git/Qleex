# DKIM CNAMEs are NOT exposed by this module — Yandex Cloud Postbox issues
# them out-of-band when `aws sesv2 create-email-identity` runs against the
# Postbox endpoint. The provision-postbox.sh script captures them and writes
# them to .secrets/<env>/postbox-dkim.json for the operator to publish in DNS.

output "sender_domain" {
  description = "Verified sender domain — echoed for downstream module wiring + provision-postbox.sh."
  value       = var.sender_domain
}

output "default_from_address" {
  description = "Default From: header. Echoed into the Lockbox bundle for application.yml binding."
  value       = var.default_from_address
}

output "yds_database_path" {
  description = "YDB serverless database path — pass to provision-postbox.sh as the Kinesis Firehose endpoint root for the configuration set's event-destination subscription."
  value       = yandex_ydb_database_serverless.postbox_events.database_path
}

output "yds_database_endpoint" {
  description = "YDB full endpoint URL — handy for `aws kinesis` debugging against the stream."
  value       = yandex_ydb_database_serverless.postbox_events.ydb_full_endpoint
}

output "yds_stream_name" {
  description = "YDS stream name — the topic Postbox writes events to. Pass to provision-postbox.sh as the Kinesis stream identifier."
  value       = yandex_ydb_topic.postbox_events_stream.name
}

output "backend_service_account_id" {
  description = "Backend Postbox-sender SA ID — useful for granting additional folder-level roles outside the module (e.g. lockbox.payloadViewer on the Postbox secret bundle)."
  value       = yandex_iam_service_account.backend_postbox.id
}

output "backend_access_key_id" {
  description = "Static access key ID — backend POSTBOX_ACCESS_KEY env var. Sensitive — published to a Lockbox bundle by the consumer environment."
  value       = yandex_iam_service_account_static_access_key.backend_postbox.access_key
  sensitive   = true
}

output "backend_secret_key" {
  description = "Static secret key — backend POSTBOX_SECRET_KEY env var. Sensitive — published to a Lockbox bundle by the consumer environment."
  value       = yandex_iam_service_account_static_access_key.backend_postbox.secret_key
  sensitive   = true
}

output "bridge_service_account_id" {
  description = "Bridge SA ID — Postbox needs this in the configuration set's IamRoleArn slot when creating the event-destination subscription."
  value       = yandex_iam_service_account.bridge.id
}

output "bridge_function_id" {
  description = "Cloud Function ID for the Postbox webhook bridge."
  value       = yandex_function.bridge.id
}

output "configuration_set_tracked_name" {
  description = "Name the operator must use when running `aws sesv2 create-configuration-set` for the engagement-tracking variant. Hardcoded to match `ConfigurationSet.TRANSACTIONAL_TRACKED.postboxName` in the backend (EmailProvider.kt) — change both together."
  value       = "transactional-tracked"
}

output "configuration_set_untracked_name" {
  description = "Name the operator must use when running `aws sesv2 create-configuration-set` for the no-engagement variant. Hardcoded to match `ConfigurationSet.TRANSACTIONAL_UNTRACKED.postboxName` in the backend (EmailProvider.kt) — change both together."
  value       = "transactional-untracked"
}
