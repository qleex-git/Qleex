# ─────────────────────────────────────────────────────────────────────────────
# Postbox identity + configuration sets + IAM + Cloud Logging + Cloud Function
# bridge that signs Postbox events with HMAC-SHA256 and forwards them to the
# backend. See ~/.claude/plans/wobbly-popping-parasol.md sections D + E + N.
# ─────────────────────────────────────────────────────────────────────────────

# Sender-domain identity. Postbox issues three DKIM CNAMEs against this domain;
# they're surfaced via outputs so the consumer environment publishes them in
# DNS. Verification waits on the CNAMEs being live — the apply will succeed
# but Postbox refuses to send until verification completes.
resource "yandex_postbox_email_identity" "this" {
  folder_id = var.folder_id
  name      = var.sender_domain
}

# ── Configuration sets ───────────────────────────────────────────────────────
# Two sets — TRACKED + UNTRACKED — gate Open/Click event emission at the
# infrastructure level. Per invariant 1 of the plan, the backend selects which
# set per-message based on the recipient's ANALYTICS consent at send time.
# This is more robust than per-message TrackOpens flags because a future
# refactor can't accidentally ignore the conditional and quietly start tracking.

resource "yandex_postbox_configuration_set" "tracked" {
  name      = "qleex-${var.environment}-transactional-tracked"
  folder_id = var.folder_id

  # When ANALYTICS=FULL — emit everything including Open + Click.
  tracking_options {
    enabled = true
  }

  reputation_options {
    reputation_metrics_enabled = true
  }

  sending_options {
    sending_enabled = true
  }
}

resource "yandex_postbox_configuration_set" "untracked" {
  name      = "qleex-${var.environment}-transactional-untracked"
  folder_id = var.folder_id

  # When ANALYTICS != FULL — Bounce + Complaint + Delivery only, NO Open/Click.
  tracking_options {
    enabled = false
  }

  reputation_options {
    reputation_metrics_enabled = true
  }

  sending_options {
    sending_enabled = true
  }
}

# ── Cloud Logging group for Postbox events ──────────────────────────────────
# Postbox doesn't emit to HTTPS directly; it routes events into a Logging group
# that the Cloud Function reads. retention_period covers replay debugging.
resource "yandex_logging_group" "postbox_events" {
  name             = "qleex-${var.environment}-postbox-events"
  folder_id        = var.folder_id
  retention_period = "${var.logging_retention_days * 24}h"
  labels           = var.labels
}

# ── IAM service account for the backend to call Postbox SES v2 API ──────────
resource "yandex_iam_service_account" "backend_postbox" {
  name        = "qleex-${var.environment}-postbox-sender"
  folder_id   = var.folder_id
  description = "Backend impersonates this SA for Postbox SES v2 sends. Static access keys mounted via Lockbox."
}

resource "yandex_resourcemanager_folder_iam_member" "backend_postbox_sender" {
  folder_id = var.folder_id
  role      = "postbox.sender"
  member    = "serviceAccount:${yandex_iam_service_account.backend_postbox.id}"
}

# IAM keys are static-access-key style (HMAC compatible with AWS SES v2 SDK).
resource "yandex_iam_service_account_static_access_key" "backend_postbox" {
  service_account_id = yandex_iam_service_account.backend_postbox.id
  description        = "Postbox sender access key — rotate ≤ annually via gen-secrets.sh."
}

# ── IAM service account for the Cloud Function bridge ────────────────────────
resource "yandex_iam_service_account" "bridge" {
  name        = "qleex-${var.environment}-postbox-bridge"
  folder_id   = var.folder_id
  description = "Cloud Function reads Postbox events from Logging and POSTs them to the backend."
}

resource "yandex_resourcemanager_folder_iam_member" "bridge_logging_reader" {
  folder_id = var.folder_id
  role      = "logging.reader"
  member    = "serviceAccount:${yandex_iam_service_account.bridge.id}"
}

# logging.writer is needed for the bridge to write its own structured logs back to
# Logging (correlation with the upstream event for incident replays).
resource "yandex_resourcemanager_folder_iam_member" "bridge_logging_writer" {
  folder_id = var.folder_id
  role      = "logging.writer"
  member    = "serviceAccount:${yandex_iam_service_account.bridge.id}"
}

# ── Cloud Function — the bridge ──────────────────────────────────────────────
# Source bundled at apply time from deploy/postbox-webhook-bridge/. Function
# trigger is the Logging group above; Postbox writes events there, the trigger
# wakes the function with each batch.
data "archive_file" "bridge_source" {
  type        = "zip"
  source_dir  = "${path.module}/../../../../deploy/postbox-webhook-bridge"
  output_path = "${path.module}/.bridge-source.zip"
}

resource "yandex_function" "bridge" {
  name               = "qleex-${var.environment}-postbox-bridge"
  description        = "HMAC-signs Postbox events from Cloud Logging and POSTs them to the backend."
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

resource "yandex_function_trigger" "postbox_events" {
  name        = "qleex-${var.environment}-postbox-bridge-trigger"
  description = "Wakes the bridge whenever Postbox writes events to the Logging group."
  folder_id   = var.folder_id

  logging {
    group_id       = yandex_logging_group.postbox_events.id
    resource_types = ["postbox.identity"]
    levels         = ["INFO"]
    batch_cutoff   = "5"
    batch_size     = "10"
  }

  function {
    id                 = yandex_function.bridge.id
    service_account_id = yandex_iam_service_account.bridge.id
  }
}
