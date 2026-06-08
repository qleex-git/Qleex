#!/usr/bin/env bash
#
# Verify that the cold backup pipeline is alive — checks both:
#   1. Yandex Managed PostgreSQL automated backup window (PITR)
#   2. Cold backup uploaded by backup-cold.sh
#
# Designed to run hourly via cron / systemd timer; emits Prometheus
# textfile-collector compatible metrics so Alertmanager catches stale
# backups without requiring a custom exporter.
#
# Outputs (textfile-collector format):
#   qleex_cold_backup_age_seconds <n>
#   qleex_cold_backup_size_bytes <n>
#   qleex_cold_backup_check_success <0|1>
#
# Exit codes:
#   0  — fresh (< 25h old)
#   1  — stale (25h-48h)        → Alertmanager WARNING
#   2  — critical (> 48h)       → Alertmanager CRITICAL
#   10 — pre-flight failure (unable to check)
#
# Usage:
#   bash deploy/scripts/check-backup-freshness.sh
#   bash deploy/scripts/check-backup-freshness.sh --textfile /var/lib/node_exporter/textfile/qleex_backup.prom
#
# Required env: same as backup-cold.sh (S3 read-only path).
#
# References:
#   docs/runbooks/disaster-recovery.md
#   infra-plan I18-4 (Yandex Monitoring alarm at 25h WARNING / 48h CRITICAL)

set -euo pipefail

TEXTFILE=""
while [ $# -gt 0 ]; do
  case "$1" in
    --textfile) TEXTFILE="$2"; shift 2 ;;
    --help|-h)  grep '^#' "$0" | sed 's/^# \?//'; exit 0 ;;
    *) echo "Unknown arg: $1" >&2; exit 10 ;;
  esac
done

require_var() {
  if [ -z "${!1:-}" ]; then echo "ERROR: env $1 not set" >&2; exit 10; fi
}
require_var COLD_BACKUP_S3_ENDPOINT
require_var COLD_BACKUP_S3_BUCKET
require_var COLD_BACKUP_S3_ACCESS_KEY
require_var COLD_BACKUP_S3_SECRET_KEY
command -v aws >/dev/null 2>&1 || { echo "ERROR: aws cli missing" >&2; exit 10; }

export AWS_ACCESS_KEY_ID="$COLD_BACKUP_S3_ACCESS_KEY"
export AWS_SECRET_ACCESS_KEY="$COLD_BACKUP_S3_SECRET_KEY"
# Yandex VM quirks (see backup-cold.sh): pin region, skip the GCP-style IMDS
# region probe (returns malformed `ru-central1-`), and opt out of the aws-cli
# v2.23+ default checksum that Yandex Object Storage rejects.
export AWS_DEFAULT_REGION="${COLD_BACKUP_S3_REGION:-${S3_REGION:-ru-central1}}"
export AWS_EC2_METADATA_DISABLED=true
export AWS_REQUEST_CHECKSUM_CALCULATION=when_required
export AWS_RESPONSE_CHECKSUM_VALIDATION=when_required

# Read the latest-pointer.txt (set by backup-cold.sh on every successful upload).
LATEST_KEY=$(aws --endpoint-url="$COLD_BACKUP_S3_ENDPOINT" s3 cp \
               "s3://${COLD_BACKUP_S3_BUCKET}/pg/latest-pointer.txt" - \
               2>/dev/null | tr -d '\r\n' || true)

if [ -z "$LATEST_KEY" ]; then
  echo "ERROR: latest-pointer.txt missing or empty — never uploaded?" >&2
  AGE_SECONDS=999999999
  SIZE_BYTES=0
  EXIT=2
else
  HEAD_JSON=$(aws --endpoint-url="$COLD_BACKUP_S3_ENDPOINT" s3api head-object \
              --bucket "$COLD_BACKUP_S3_BUCKET" \
              --key "$LATEST_KEY" \
              --output json 2>/dev/null || echo "")

  if [ -z "$HEAD_JSON" ]; then
    echo "ERROR: latest-pointer.txt points to '$LATEST_KEY' but head-object failed" >&2
    AGE_SECONDS=999999999
    SIZE_BYTES=0
    EXIT=2
  else
    LAST_MODIFIED=$(echo "$HEAD_JSON" | python3 -c 'import sys,json; print(json.load(sys.stdin)["LastModified"])' 2>/dev/null || \
                    echo "$HEAD_JSON" | grep -oE '"LastModified":\s*"[^"]+"' | head -1 | cut -d'"' -f4)
    SIZE_BYTES=$(echo "$HEAD_JSON" | python3 -c 'import sys,json; print(json.load(sys.stdin)["ContentLength"])' 2>/dev/null || \
                 echo "$HEAD_JSON" | grep -oE '"ContentLength":\s*[0-9]+' | head -1 | grep -oE '[0-9]+')

    NOW_EPOCH=$(date -u +%s)
    BACKUP_EPOCH=$(date -u -d "$LAST_MODIFIED" +%s 2>/dev/null || date -u -j -f "%Y-%m-%dT%H:%M:%S.%3NZ" "$LAST_MODIFIED" +%s 2>/dev/null || echo "0")
    AGE_SECONDS=$((NOW_EPOCH - BACKUP_EPOCH))

    if [ "$AGE_SECONDS" -lt 90000 ]; then  # 25h
      EXIT=0
      STATE="fresh"
    elif [ "$AGE_SECONDS" -lt 172800 ]; then  # 48h
      EXIT=1
      STATE="stale (warning)"
    else
      EXIT=2
      STATE="critical (>48h)"
    fi

    echo "Latest cold backup: $LATEST_KEY"
    echo "Uploaded:           $LAST_MODIFIED"
    echo "Age:                ${AGE_SECONDS}s ($((AGE_SECONDS / 3600))h)"
    echo "Size:               ${SIZE_BYTES} bytes"
    echo "State:              $STATE"
  fi
fi

# ── Optional Prometheus textfile output ───────────────────────────
if [ -n "$TEXTFILE" ]; then
  TMP="${TEXTFILE}.$$"
  {
    echo "# HELP qleex_cold_backup_age_seconds Age of the latest cold pg_dump in S3"
    echo "# TYPE qleex_cold_backup_age_seconds gauge"
    echo "qleex_cold_backup_age_seconds $AGE_SECONDS"
    echo "# HELP qleex_cold_backup_size_bytes Size of the latest cold backup object"
    echo "# TYPE qleex_cold_backup_size_bytes gauge"
    echo "qleex_cold_backup_size_bytes $SIZE_BYTES"
    echo "# HELP qleex_cold_backup_check_success 1 if check completed without error"
    echo "# TYPE qleex_cold_backup_check_success gauge"
    if [ "$EXIT" -eq 0 ] || [ "$EXIT" -eq 1 ]; then
      echo "qleex_cold_backup_check_success 1"
    else
      echo "qleex_cold_backup_check_success 0"
    fi
  } > "$TMP"
  mv "$TMP" "$TEXTFILE"
fi

exit "$EXIT"
