# ─────────────────────────────────────────────────────────────────────────────
# Postbox transport — IAM + YDB serverless event store + YDS stream + Cloud
# Function bridge that signs Postbox events with HMAC-SHA256 and forwards them
# to the backend.
#
# WARNING — Postbox identity + configuration set + event-destination
# subscription are NOT provisioned by Terraform. The yandex-cloud/yandex
# provider (~> 0.135) does not expose `yandex_postbox_*` resources.
#
# Per the official onboarding flow (yandex.cloud/en/docs/postbox/operations/
# create-configuration), Postbox is SES v2 compatible and is provisioned via
# `aws sesv2` CLI calls against the Postbox endpoint. After this module
# applies, run:
#
#     ./deploy/scripts/provision-postbox.sh <env> <sender-domain>
#
# That script:
#   1. `aws sesv2 create-email-identity` — registers the sender domain.
#   2. `aws sesv2 create-configuration-set` — creates the config sets
#      `qleex-<env>-transactional-tracked` (engagement on) and
#      `qleex-<env>-transactional-untracked` (engagement off).
#   3. `aws sesv2 create-configuration-set-event-destination` — wires both
#      sets to the YDS stream this module provisions, via the Kinesis
#      Firehose destination shape Postbox accepts.
#
# The module's TF-managed outputs (`yds_database_path`, `yds_stream_name`,
# `bridge_service_account_id`) feed back into the script.
# ─────────────────────────────────────────────────────────────────────────────

# ── YDB serverless database — event store backing the YDS stream ─────────────
resource "yandex_ydb_database_serverless" "postbox_events" {
  name        = "qleex-${var.environment}-postbox-events"
  folder_id   = var.folder_id
  description = "Backs the Postbox event YDS stream. Postbox writes Bounce/Complaint/Delivery/Open/Click/Subscription events here; the bridge function reads them via the data_streams trigger."
  labels      = var.labels
}

# ── YDS stream (YDB topic) — the actual event channel Postbox writes to ─────
resource "yandex_ydb_topic" "postbox_events_stream" {
  database_endpoint = yandex_ydb_database_serverless.postbox_events.ydb_full_endpoint
  name              = "qleex-${var.environment}-postbox-events"

  supported_codecs    = ["raw"]
  partitions_count    = 2
  # provider ≥0.201 renamed retention_period_ms → retention_period_hours.
  retention_period_hours = var.logging_retention_days * 24

  consumer {
    name             = "qleex-${var.environment}-bridge"
    supported_codecs = ["raw"]
  }
}

# ── IAM service account: backend → Postbox SES v2 API sends ──────────────────
resource "yandex_iam_service_account" "backend_postbox" {
  name        = "qleex-${var.environment}-postbox-sender"
  folder_id   = var.folder_id
  description = "Backend impersonates this SA for Postbox SES v2 sends. Static access keys (HMAC-SHA256, AWS-compatible) mounted via Lockbox."
}

resource "yandex_resourcemanager_folder_iam_member" "backend_postbox_sender" {
  folder_id = var.folder_id
  role      = "postbox.sender"
  member    = "serviceAccount:${yandex_iam_service_account.backend_postbox.id}"
}

resource "yandex_iam_service_account_static_access_key" "backend_postbox" {
  service_account_id = yandex_iam_service_account.backend_postbox.id
  description        = "Postbox sender access key — rotate ≤ annually via tofu apply -replace=..."
}

# ── IAM service account: Cloud Function bridge ───────────────────────────────
resource "yandex_iam_service_account" "bridge" {
  name        = "qleex-${var.environment}-postbox-bridge"
  folder_id   = var.folder_id
  description = "Cloud Function reads Postbox events from the YDS stream and POSTs them HMAC-signed to the backend webhook."
}

# yds.admin on the stream's owning folder — covers data_streams trigger reads.
resource "yandex_resourcemanager_folder_iam_member" "bridge_yds_admin" {
  folder_id = var.folder_id
  role      = "yds.admin"
  member    = "serviceAccount:${yandex_iam_service_account.bridge.id}"
}

# functions.functionInvoker so the trigger can invoke the function.
resource "yandex_resourcemanager_folder_iam_member" "bridge_function_invoker" {
  folder_id = var.folder_id
  role      = "functions.functionInvoker"
  member    = "serviceAccount:${yandex_iam_service_account.bridge.id}"
}

# ── Cloud Function — the bridge ──────────────────────────────────────────────
data "archive_file" "bridge_source" {
  type        = "zip"
  source_dir  = "${path.module}/../../../../deploy/postbox-webhook-bridge"
  output_path = "${path.module}/.bridge-source.zip"
}

resource "yandex_function" "bridge" {
  name               = "qleex-${var.environment}-postbox-bridge"
  description        = "HMAC-signs Postbox events from the YDS stream and POSTs them to the backend."
  folder_id          = var.folder_id
  user_hash          = data.archive_file.bridge_source.output_sha256
  runtime            = "nodejs20"
  entrypoint         = "index.handler"
  memory             = 128
  execution_timeout  = "30"
  service_account_id = yandex_iam_service_account.bridge.id

  environment = {
    QLEEX_WEBHOOK_TARGET_URL = var.webhook_target_url
    QLEEX_WEBHOOK_SECRET     = var.webhook_signing_secret
    QLEEX_ENVIRONMENT        = var.environment
  }

  content {
    zip_filename = data.archive_file.bridge_source.output_path
  }

  labels = var.labels
}

# ── Trigger: YDS data_streams subscription wakes the bridge per batch ──────
resource "yandex_function_trigger" "postbox_events" {
  name        = "qleex-${var.environment}-postbox-bridge-trigger"
  description = "Wakes the bridge whenever Postbox writes events to the YDS stream."
  folder_id   = var.folder_id

  data_streams {
    database           = yandex_ydb_database_serverless.postbox_events.database_path
    stream_name        = yandex_ydb_topic.postbox_events_stream.name
    service_account_id = yandex_iam_service_account.bridge.id
    batch_cutoff       = "5"
    batch_size         = "10"
  }

  function {
    id                 = yandex_function.bridge.id
    service_account_id = yandex_iam_service_account.bridge.id
  }
}
