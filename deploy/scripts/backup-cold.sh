#!/usr/bin/env bash
#
# Cold backup: pg_dump → compressed → encrypted → Yandex Object Storage.
#
# This is the **second echelon** of database protection. The first is
# Yandex Managed PostgreSQL's PITR (14-day window in Phase 1, 30-day
# in Phase 2 — see infra-plan I18). This script gives us a recoverable
# snapshot that survives:
#   - YC account compromise
#   - Accidental deletion of the managed cluster
#   - PITR window exhaustion (rare; happens after multi-week incident)
#
# Schedule: weekly Sunday 03:30 Moscow time via systemd timer or cron
# (see backup-cold.cron template at the bottom of this directory).
#
# Storage: bucket `qleex-cold-backups` (NOT the media bucket — separate
# IAM SA, separate quota, server-side encryption mandatory).
#
# Usage:
#   bash deploy/scripts/backup-cold.sh
#   bash deploy/scripts/backup-cold.sh --dry-run
#
# Required env (loaded from /opt/qleex/.env.prod or Lockbox):
#   DATABASE_URL              jdbc:postgresql://host:6432/qleex...
#   DATABASE_USERNAME         qleex
#   DATABASE_PASSWORD         <password>
#   COLD_BACKUP_S3_ENDPOINT   https://storage.yandexcloud.net
#   COLD_BACKUP_S3_BUCKET     qleex-cold-backups
#   COLD_BACKUP_S3_ACCESS_KEY <separate from media SA>
#   COLD_BACKUP_S3_SECRET_KEY <separate from media SA>
#   COLD_BACKUP_GPG_RECIPIENT  ops@qleex.com  (key-id of GPG public key
#                              imported into the backup host's keyring)
#
# Exit codes:
#   0 — success (object uploaded + size-sane)
#   1 — pre-flight failure (missing env / tool / unreachable PG)
#   2 — pg_dump failed
#   3 — upload failed
#   4 — verification failed (object not present after upload)
#
# References:
#   docs/runbooks/disaster-recovery.md — restore procedure
#   docs/secrets-rotation.md — backup-bucket SA key rotation
#   infra-plan I18-3..5

set -euo pipefail

DRY_RUN=false
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) DRY_RUN=true; shift ;;
    --help|-h) grep '^#' "$0" | sed 's/^# \?//'; exit 0 ;;
    *) echo "Unknown arg: $1" >&2; exit 1 ;;
  esac
done

# ── Pre-flight ─────────────────────────────────────────────────────
require_var() {
  local name="$1"
  if [ -z "${!name:-}" ]; then
    echo "ERROR: env var $name is not set" >&2
    exit 1
  fi
}

require_cmd() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "ERROR: '$1' is required but not in PATH" >&2
    exit 1
  fi
}

require_var DATABASE_URL
require_var DATABASE_USERNAME
require_var DATABASE_PASSWORD
require_var COLD_BACKUP_S3_ENDPOINT
require_var COLD_BACKUP_S3_BUCKET
require_var COLD_BACKUP_S3_ACCESS_KEY
require_var COLD_BACKUP_S3_SECRET_KEY
require_var COLD_BACKUP_GPG_RECIPIENT

# When the Postgres cluster runs as a docker container on a private compose
# network (its host `postgres` is NOT resolvable from the VM host), set
# COLD_BACKUP_PG_DOCKER_CONTAINER=<container> to run pg_dump/pg_isready INSIDE
# the container (where the DB is local). zstd/gpg/aws still run on the host on
# the dumped stream. Unset → original host-direct pg_dump path.
PG_DOCKER="${COLD_BACKUP_PG_DOCKER_CONTAINER:-}"

# pg_dump is only required on the HOST when not delegating to a container.
[ -n "$PG_DOCKER" ] || require_cmd pg_dump
require_cmd zstd
require_cmd gpg
require_cmd aws

# Parse JDBC URL → libpq form. JDBC: jdbc:postgresql://host:port/db?...
JDBC_BODY="${DATABASE_URL#jdbc:postgresql://}"
PG_HOST_PORT="${JDBC_BODY%%/*}"
PG_DB_PARAMS="${JDBC_BODY#*/}"
PG_DB="${PG_DB_PARAMS%%\?*}"
PG_HOST="${PG_HOST_PORT%%:*}"
PG_PORT="${PG_HOST_PORT##*:}"
if [ "$PG_PORT" = "$PG_HOST" ]; then PG_PORT=6432; fi

export PGHOST="$PG_HOST"
export PGPORT="$PG_PORT"
export PGUSER="$DATABASE_USERNAME"
# PGPASSWORD via env is visible in `ps` for the duration of pg_dump.
# Acceptable on a single-tenant prod VM (only `ubuntu` user can ps).
# For shared-tenant environments switch to ~/.pgpass with mode 0600.
export PGPASSWORD="$DATABASE_PASSWORD"
export PGDATABASE="$PG_DB"

# Connectivity probe — fail fast if cluster is unreachable. In docker mode the
# DB is local to the container, so probe inside it (host `postgres` won't resolve).
if [ -n "$PG_DOCKER" ]; then
  if ! docker exec "$PG_DOCKER" pg_isready -U "$PGUSER" -d "$PG_DB" -t 10 >/dev/null 2>&1; then
    echo "ERROR: pg_isready failed inside container $PG_DOCKER" >&2
    exit 1
  fi
elif ! pg_isready -h "$PG_HOST" -p "$PG_PORT" -t 10 >/dev/null 2>&1; then
  echo "ERROR: pg_isready failed for $PG_HOST:$PG_PORT" >&2
  exit 1
fi

# ── Dump ───────────────────────────────────────────────────────────
TS=$(date -u +%Y%m%dT%H%M%SZ)
WORK_DIR=$(mktemp -d)
trap 'rm -rf "$WORK_DIR"' EXIT

DUMP_FILE="$WORK_DIR/qleex-${TS}.dump"
COMPRESSED="$WORK_DIR/qleex-${TS}.dump.zst"
ENCRYPTED="$WORK_DIR/qleex-${TS}.dump.zst.gpg"
S3_KEY="pg/qleex-${TS}.dump.zst.gpg"

echo "[backup-cold] Dumping $PG_DB at $PG_HOST → $DUMP_FILE"

if $DRY_RUN; then
  echo "[backup-cold] DRY RUN — skipping pg_dump / upload"
  exit 0
fi

# Custom format (-F c) is parallel-restore-able and supports selective
# restore. -Z 0 disables built-in compression — we use zstd downstream
# for better ratio + speed.
if [ -n "$PG_DOCKER" ]; then
  # Dump from inside the container (DB is local there) → stream to the host file.
  # PGPASSWORD passed via -e so it isn't in the container's argv.
  if ! docker exec -e PGPASSWORD="$PGPASSWORD" "$PG_DOCKER" \
        pg_dump -U "$PGUSER" -F c -Z 0 --no-owner --no-privileges "$PG_DB" > "$DUMP_FILE"; then
    echo "ERROR: pg_dump (docker exec $PG_DOCKER) failed" >&2
    exit 2
  fi
elif ! pg_dump -F c -Z 0 --no-owner --no-privileges -f "$DUMP_FILE" "$PG_DB"; then
  echo "ERROR: pg_dump failed" >&2
  exit 2
fi

DUMP_SIZE=$(stat -c%s "$DUMP_FILE" 2>/dev/null || stat -f%z "$DUMP_FILE")
if [ "$DUMP_SIZE" -lt 1024 ]; then
  echo "ERROR: dump file is suspiciously small ($DUMP_SIZE bytes); aborting upload" >&2
  exit 2
fi
echo "[backup-cold] Dump size: $DUMP_SIZE bytes"

# ── Compress ───────────────────────────────────────────────────────
echo "[backup-cold] Compressing with zstd -19 → $COMPRESSED"
zstd -q -19 -o "$COMPRESSED" "$DUMP_FILE"

# ── Encrypt (GPG public-key — only ops keypair can decrypt) ────────
# Pre-req: ops public key imported and ULTIMATE-trusted on this host:
#   gpg --import ops-pubkey.asc
#   echo "<KEY-FINGERPRINT>:6:" | gpg --import-ownertrust
# Once trust is set, encrypt without --trust-model always (which would
# accept any key, defeating the purpose of public-key encryption).
echo "[backup-cold] Encrypting for GPG recipient $COLD_BACKUP_GPG_RECIPIENT"
gpg --batch --yes \
    --recipient "$COLD_BACKUP_GPG_RECIPIENT" \
    --output "$ENCRYPTED" \
    --encrypt "$COMPRESSED"

ENC_SIZE=$(stat -c%s "$ENCRYPTED" 2>/dev/null || stat -f%z "$ENCRYPTED")
echo "[backup-cold] Encrypted size: $ENC_SIZE bytes"

# ── Upload (S3 v4 sigv4 via aws-cli) ───────────────────────────────
export AWS_ACCESS_KEY_ID="$COLD_BACKUP_S3_ACCESS_KEY"
export AWS_SECRET_ACCESS_KEY="$COLD_BACKUP_S3_SECRET_KEY"
# Yandex Object Storage region is `ru-central1`. Pin it explicitly and disable
# the EC2-IMDS region probe — on a Yandex VM the (GCP-style) metadata server
# returns a malformed region (`ru-central1-`) that aws-cli rejects.
export AWS_DEFAULT_REGION="${COLD_BACKUP_S3_REGION:-${S3_REGION:-ru-central1}}"
export AWS_EC2_METADATA_DISABLED=true
# aws-cli v2.23+ sends a default CRC32 integrity checksum (trailer) that Yandex
# Object Storage (and other S3-compatible stores) reject with "InvalidRequest".
# Opt out so only the standard SigV4 signature is used.
export AWS_REQUEST_CHECKSUM_CALCULATION=when_required
export AWS_RESPONSE_CHECKSUM_VALIDATION=when_required

echo "[backup-cold] Uploading to s3://${COLD_BACKUP_S3_BUCKET}/${S3_KEY}"

if ! aws --endpoint-url="$COLD_BACKUP_S3_ENDPOINT" s3 cp \
       "$ENCRYPTED" "s3://${COLD_BACKUP_S3_BUCKET}/${S3_KEY}" \
       --metadata "dump-size=${DUMP_SIZE},pg-host=${PG_HOST},pg-db=${PG_DB},taken-at=${TS}" \
       2>&1; then
  echo "ERROR: S3 upload failed" >&2
  exit 3
fi

# ── Verify object is actually present + same size ──────────────────
REMOTE_SIZE=$(aws --endpoint-url="$COLD_BACKUP_S3_ENDPOINT" \
                s3api head-object \
                --bucket "$COLD_BACKUP_S3_BUCKET" \
                --key "$S3_KEY" \
                --query 'ContentLength' \
                --output text 2>/dev/null || echo "")

if [ "$REMOTE_SIZE" != "$ENC_SIZE" ]; then
  echo "ERROR: post-upload verify failed (local=$ENC_SIZE remote=$REMOTE_SIZE)" >&2
  exit 4
fi

# Update the "latest" pointer so check-backup-freshness can find this
# without listing the whole bucket.
# aws-cli v2 requires --body to be a real file path (not /dev/stdin), so write
# the pointer to a temp file first.
POINTER_FILE="$WORK_DIR/latest-pointer.txt"
printf '%s' "$S3_KEY" > "$POINTER_FILE"
aws --endpoint-url="$COLD_BACKUP_S3_ENDPOINT" s3api put-object \
    --bucket "$COLD_BACKUP_S3_BUCKET" \
    --key "pg/latest-pointer.txt" \
    --body "$POINTER_FILE" \
    --content-type "text/plain" \
    >/dev/null

echo ""
echo "✓ Cold backup uploaded: s3://${COLD_BACKUP_S3_BUCKET}/${S3_KEY} ($ENC_SIZE bytes)"
echo "  latest-pointer.txt updated"
