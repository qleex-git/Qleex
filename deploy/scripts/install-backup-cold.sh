#!/usr/bin/env bash
#
# install-backup-cold.sh — one-shot installer for the cold-backup pipeline.
#
# Closes I18 ops-apply: turns the manual "create bucket + cron + GPG keyring
# + log dirs" 4-6h checklist into a single sudo-able script. After
# bootstrap-vm.sh has run, this completes the second-echelon DB protection
# (Yandex Managed PG PITR is the first echelon).
#
# What this DOES:
#   1. Verify pre-conditions: prod VM, .env.prod present, bucket + GPG
#      env vars set, gpg + zstd + aws CLI installed (apt-get if missing)
#   2. Import the COLD_BACKUP_GPG_RECIPIENT public key into the system
#      keyring (idempotent — skip if already imported)
#   3. Create /var/log/qleex/ + /var/lib/node_exporter/textfile/
#   4. Install /etc/cron.d/qleex-backup-cold from the checked-in template
#   5. Run a single backup-cold.sh now (--dry-run unless --apply) so
#      operator sees the full pipeline succeed before depending on cron
#   6. Verify check-backup-freshness.sh emits a metric file
#
# What this DOES NOT:
#   - Create the YOS bucket (Terraform `cold_backup_bucket` module does
#     that as part of `tofu apply environments/prod`)
#   - Generate the GPG key pair (operator generates locally, imports
#     public key here, keeps private key on encrypted laptop / 1Password)
#
# Usage:
#   sudo bash deploy/scripts/install-backup-cold.sh           # dry-run + install cron
#   sudo bash deploy/scripts/install-backup-cold.sh --apply   # also runs a real backup now
#   sudo bash deploy/scripts/install-backup-cold.sh --skip-test  # install only, no backup run
#
# Pre-requisites:
#   - bootstrap-vm.sh has run (.env.prod present at /opt/qleex/.env.prod)
#   - COLD_BACKUP_GPG_RECIPIENT in .env.prod points at an already-imported
#     pubkey OR a .asc file at /tmp/qleex-backup-pubkey.asc on first run
#   - Terraform cold_backup_bucket applied (Track A6)
#
# Exit codes:
#   0  — installed cleanly, optional test backup succeeded
#   1  — pre-condition failed (missing env / tool / bucket unreachable)
#   2  — usage error
#   3  — test backup failed (cron still installed, but investigate)

set -euo pipefail

QLEEX_DIR=/opt/qleex
ENV_FILE="$QLEEX_DIR/.env.prod"
APPLY=false
SKIP_TEST=false

while [ $# -gt 0 ]; do
  case "$1" in
    --apply)     APPLY=true; shift ;;
    --skip-test) SKIP_TEST=true; shift ;;
    -h|--help)
      sed -n '1,/^set -euo/p' "$0" | sed 's/^# \{0,1\}//' | head -n -2
      exit 0
      ;;
    *) echo "ERROR: unknown arg $1" >&2; exit 2 ;;
  esac
done

log() { printf '\033[1;36m[install-backup-cold]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[install-backup-cold WARN]\033[0m %s\n' "$*" >&2; }

# ── 1. Pre-flight ─────────────────────────────────────────────────────
if [ "$(id -u)" -ne 0 ]; then
  echo "ERROR: must run as root (try: sudo bash $0)" >&2
  exit 2
fi

if [ ! -f "$ENV_FILE" ]; then
  echo "ERROR: $ENV_FILE missing — run bootstrap-vm.sh first." >&2
  exit 1
fi

# Source env file into a subshell-friendly form for required-key probe.
# We can't `set -a; . $ENV_FILE` directly because that pollutes our
# script env across the rest of the install (bad for idempotency).
require_env() {
  local key="$1"
  if ! grep -q "^${key}=" "$ENV_FILE"; then
    echo "ERROR: $key missing from $ENV_FILE" >&2
    return 1
  fi
}

REQUIRED_KEYS="DATABASE_URL DATABASE_USERNAME DATABASE_PASSWORD COLD_BACKUP_S3_ENDPOINT COLD_BACKUP_S3_BUCKET COLD_BACKUP_S3_ACCESS_KEY COLD_BACKUP_S3_SECRET_KEY COLD_BACKUP_GPG_RECIPIENT"
MISSING=0
for key in $REQUIRED_KEYS; do
  require_env "$key" || MISSING=$((MISSING + 1))
done
if [ "$MISSING" -gt 0 ]; then
  echo "" >&2
  echo "Add the missing keys to Lockbox 'qleex-prod-app-env' and re-run" >&2
  echo "fetch-secrets.sh, then retry this installer." >&2
  exit 1
fi
log "All required env keys present in $ENV_FILE"

# ── 2. Tool dependencies ──────────────────────────────────────────────
NEED_APT=""
for cmd in pg_dump zstd gpg aws; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    case "$cmd" in
      pg_dump) NEED_APT="$NEED_APT postgresql-client" ;;
      zstd)    NEED_APT="$NEED_APT zstd" ;;
      gpg)     NEED_APT="$NEED_APT gnupg" ;;
      aws)     NEED_APT="$NEED_APT awscli" ;;
    esac
  fi
done

if [ -n "$NEED_APT" ]; then
  log "Installing missing tools:$NEED_APT"
  apt-get update -qq
  # shellcheck disable=SC2086  # intentional word-splitting on space-separated list
  apt-get install -y -qq $NEED_APT
fi

for cmd in pg_dump zstd gpg aws; do
  log "$cmd: $(command -v "$cmd")"
done

# ── 3. GPG keyring import ─────────────────────────────────────────────
GPG_RECIPIENT=$(grep '^COLD_BACKUP_GPG_RECIPIENT=' "$ENV_FILE" | cut -d= -f2- | tr -d '"')
if gpg --list-keys "$GPG_RECIPIENT" >/dev/null 2>&1; then
  log "GPG public key for '$GPG_RECIPIENT' already in keyring"
elif [ -f /tmp/qleex-backup-pubkey.asc ]; then
  log "Importing GPG public key from /tmp/qleex-backup-pubkey.asc…"
  gpg --import /tmp/qleex-backup-pubkey.asc
  if ! gpg --list-keys "$GPG_RECIPIENT" >/dev/null 2>&1; then
    echo "ERROR: imported key does not match recipient '$GPG_RECIPIENT'" >&2
    echo "       Verify COLD_BACKUP_GPG_RECIPIENT in Lockbox matches the" >&2
    echo "       email/uid on the public key." >&2
    exit 1
  fi
  log "GPG import OK. Removing /tmp/qleex-backup-pubkey.asc — keep private key on operator's encrypted laptop only."
  rm -f /tmp/qleex-backup-pubkey.asc
else
  echo "ERROR: GPG public key for '$GPG_RECIPIENT' not in keyring," >&2
  echo "       and no /tmp/qleex-backup-pubkey.asc to import." >&2
  echo "" >&2
  echo "Generate a GPG key pair on the operator laptop:" >&2
  echo "    gpg --quick-generate-key '$GPG_RECIPIENT' rsa4096 cert,sign,encr 5y" >&2
  echo "    gpg --armor --export '$GPG_RECIPIENT' > qleex-backup-pubkey.asc" >&2
  echo "" >&2
  echo "scp qleex-backup-pubkey.asc to /tmp/qleex-backup-pubkey.asc on the" >&2
  echo "VM, then re-run this installer. Keep the PRIVATE key in 1Password" >&2
  echo "or encrypted-laptop-only — it's needed for restore but never on the VM." >&2
  exit 1
fi

# ── 4. Log directories ────────────────────────────────────────────────
install -d -o ubuntu -g ubuntu -m 0755 /var/log/qleex
install -d -o ubuntu -g ubuntu -m 0755 /var/lib/node_exporter/textfile
log "Log + Prometheus textfile directories ready"

# ── 5. Cron install ───────────────────────────────────────────────────
SRC="$QLEEX_DIR/deploy/scripts/backup-cold.cron.template"
DST=/etc/cron.d/qleex-backup-cold
if [ ! -f "$SRC" ]; then
  echo "ERROR: cron template missing at $SRC" >&2
  exit 1
fi

if [ -f "$DST" ] && cmp -s "$SRC" "$DST"; then
  log "Cron file already up-to-date at $DST"
else
  install -m 0644 "$SRC" "$DST"
  log "Installed cron at $DST"
fi

# ── 6. Test run ───────────────────────────────────────────────────────
if [ "$SKIP_TEST" = "true" ]; then
  log "Skipping test backup (per --skip-test)."
elif [ "$APPLY" = "true" ]; then
  log "Running real backup-cold.sh (will produce a real S3 object)…"
  if ! sudo -u ubuntu "$QLEEX_DIR/deploy/scripts/run-with-env.sh" "$ENV_FILE" "$QLEEX_DIR/deploy/scripts/backup-cold.sh"; then
    warn "Test backup failed. Cron is installed but FIRST RUN broken — fix before next Sunday."
    exit 3
  fi
  log "✓ Test backup completed."
else
  log "Running backup-cold.sh --dry-run (does NOT upload)…"
  if ! sudo -u ubuntu "$QLEEX_DIR/deploy/scripts/run-with-env.sh" "$ENV_FILE" "$QLEEX_DIR/deploy/scripts/backup-cold.sh" --dry-run; then
    warn "Dry-run failed. Investigate before running with --apply."
    exit 3
  fi
  log "✓ Dry-run successful. Run again with --apply to do a real first backup,"
  log "  or wait for cron (Sunday 00:30 UTC = 03:30 Moscow)."
fi

# ── 7. Freshness probe ────────────────────────────────────────────────
if sudo -u ubuntu bash -c "set -a && . $ENV_FILE && set +a && $QLEEX_DIR/deploy/scripts/check-backup-freshness.sh --textfile /var/lib/node_exporter/textfile/qleex_backup.prom"; then
  log "✓ check-backup-freshness.sh emitted Prometheus textfile."
else
  warn "Freshness check exited non-zero — expected if first backup hasn't run yet."
fi

log ""
log "Install complete."
log "  Cron:      $DST  (weekly Sun 00:30 UTC + hourly freshness)"
log "  Logs:      /var/log/qleex/backup-cold.log + /var/log/qleex/backup-check.log"
log "  Metrics:   /var/lib/node_exporter/textfile/qleex_backup.prom"
log ""
log "Verify next Monday morning: ls -la /var/log/qleex/  and look for last Sunday entry."
log "Restore drill: docs/runbooks/disaster-recovery.md (run quarterly)."
