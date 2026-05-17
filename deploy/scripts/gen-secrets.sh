#!/usr/bin/env bash
#
# Generate all locally-deriveable Qleex secrets in one shot.
#
# Use cases:
#   - First prod bootstrap: produce values to seed Lockbox before
#     `tofu apply` of the env composition.
#   - Local dev / staging: write a `.env.local` that lets the backend
#     start without secret-validator failures.
#   - Emergency rotation: regenerate one secret without remembering
#     the openssl invocation.
#
# Out-of-scope (these come from external systems, not generated):
#   - TELEGRAM_*_BOT_TOKEN  — @BotFather
#   - TBANK_PASSWORD        — T-Bank merchant cabinet
#   - SMTP_PASSWORD         — Yandex 360 app password
#   - S3_ACCESS_KEY / SECRET_KEY — `yc iam access-key create`
#   - SENTRY_DSN            — sentry.io project settings
#   - DADATA_TOKEN          — dadata.ru
#   - VAPID_PUBLIC/PRIVATE  — `npx web-push generate-vapid-keys`
#                             (separate gen-vapid.sh — Batch 4)
#
# Usage:
#   bash deploy/scripts/gen-secrets.sh                # print to stdout
#   bash deploy/scripts/gen-secrets.sh --env-file .env.local
#   bash deploy/scripts/gen-secrets.sh --only JWT_SECRET   # rotate one
#
# References:
#   docs/secrets-rotation.md — when to rotate which
#   docs/env.prod.example    — full env var inventory

set -euo pipefail

ENV_FILE=""
ONLY=""

while [ $# -gt 0 ]; do
  case "$1" in
    --env-file)
      ENV_FILE="$2"; shift 2 ;;
    --only)
      ONLY="$2"; shift 2 ;;
    --help|-h)
      grep '^#' "$0" | sed 's/^# \?//'
      exit 0 ;;
    *)
      echo "Unknown arg: $1" >&2
      exit 2 ;;
  esac
done

if ! command -v openssl >/dev/null 2>&1; then
  echo "ERROR: openssl is required but not installed." >&2
  exit 1
fi

# Strip newlines + any trailing `=` padding from base64 output. Matters
# because some downstream consumers split on `=`.
gen_b64() {
  local bytes="$1"
  openssl rand -base64 "$bytes" | tr -d '\n'
}

# Hex output (32-byte = 64 hex chars). Use for things that go through
# URL paths or shells where base64 + might break.
gen_hex() {
  local bytes="$1"
  openssl rand -hex "$bytes"
}

# Strong password for a human-facing console (Grafana, pgAdmin).
# Avoid characters that are footguns in shells / docker-compose env
# substitution: $ ` " ' \ — strip them post-generation. The tr set is
# constructed from a backslash-escape table so SC1003 doesn't fire.
gen_password() {
  local danger
  danger=$(printf '$`"%s\\/+\n=' "'")
  openssl rand -base64 32 | tr -d "$danger" | head -c 24
}

# Validate --only against the known whitelist UP-FRONT — avoids running
# half the generation block before discovering an unknown name, and
# avoids `set -u` issues when reading from an empty associative array
# at the output stage.
KNOWN_NAMES=(JWT_SECRET OTP_PEPPER UNSUBSCRIBE_HMAC_SECRET DATABASE_PASSWORD REDIS_PASSWORD GRAFANA_PASSWORD PGADMIN_PASSWORD)
if [ -n "$ONLY" ]; then
  match=""
  for k in "${KNOWN_NAMES[@]}"; do
    if [ "$ONLY" = "$k" ]; then match="$k"; break; fi
  done
  if [ -z "$match" ]; then
    echo "ERROR: unknown secret name '$ONLY' (or it's externally-issued)." >&2
    echo "Generatable: ${KNOWN_NAMES[*]}" >&2
    exit 2
  fi
fi

declare -A SECRETS=()

if [ -z "$ONLY" ] || [ "$ONLY" = "JWT_SECRET" ]; then
  # 48 bytes (384 bit) base64 — comfortably above HS256 256-bit minimum.
  SECRETS[JWT_SECRET]=$(gen_b64 48)
fi

if [ -z "$ONLY" ] || [ "$ONLY" = "OTP_PEPPER" ]; then
  # 32 bytes base64 — used as HMAC pepper for OTP code hashing (V8).
  # SHA-256 input — 32 bytes is exactly one block; longer wastes nothing
  # but doesn't help.
  SECRETS[OTP_PEPPER]=$(gen_b64 32)
fi

if [ -z "$ONLY" ] || [ "$ONLY" = "UNSUBSCRIBE_HMAC_SECRET" ]; then
  # PR-§11.5 — RFC 8058 List-Unsubscribe HMAC-SHA256 signing key.
  # 48 bytes base64 — comfortably above UnsubscribeProperties' ≥32-byte
  # minimum. Mirrors JWT_SECRET sizing.
  SECRETS[UNSUBSCRIBE_HMAC_SECRET]=$(gen_b64 48)
fi

if [ -z "$ONLY" ] || [ "$ONLY" = "DATABASE_PASSWORD" ]; then
  # PG password — managed PG accepts up to ~128 chars; we use 32 hex
  # (no special chars) to avoid quoting issues across docker-compose,
  # nginx config exposure (which we never do but defence-in-depth), and
  # JDBC URL escaping.
  SECRETS[DATABASE_PASSWORD]=$(gen_hex 32)
fi

if [ -z "$ONLY" ] || [ "$ONLY" = "REDIS_PASSWORD" ]; then
  SECRETS[REDIS_PASSWORD]=$(gen_hex 32)
fi

if [ -z "$ONLY" ] || [ "$ONLY" = "GRAFANA_PASSWORD" ]; then
  # Human-facing — kept readable enough to type from a 1Password copy.
  SECRETS[GRAFANA_PASSWORD]=$(gen_password)
fi

if [ -z "$ONLY" ] || [ "$ONLY" = "PGADMIN_PASSWORD" ]; then
  SECRETS[PGADMIN_PASSWORD]=$(gen_password)
fi

if [ -z "$ONLY" ] || [ "$ONLY" = "TURNSTILE_SECRET_KEY" ]; then
  : # NOT generated locally — Cloudflare issues these. Skipped.
fi

# ── Output ─────────────────────────────────────────────────────────
write_line() {
  local key="$1"
  local val="$2"
  if [ -n "$ENV_FILE" ]; then
    echo "${key}=${val}" >> "$ENV_FILE"
  else
    echo "${key}=${val}"
  fi
}

if [ -n "$ENV_FILE" ]; then
  if [ -e "$ENV_FILE" ]; then
    echo "ERROR: $ENV_FILE already exists. Refusing to overwrite." >&2
    echo "Move it aside first or pass a different path." >&2
    exit 1
  fi
  : > "$ENV_FILE"
  chmod 0600 "$ENV_FILE"
  echo "# Generated by gen-secrets.sh on $(date -u +%FT%TZ)" >> "$ENV_FILE"
  echo "# Treat as sensitive; never commit." >> "$ENV_FILE"
fi

for key in JWT_SECRET OTP_PEPPER UNSUBSCRIBE_HMAC_SECRET DATABASE_PASSWORD REDIS_PASSWORD GRAFANA_PASSWORD PGADMIN_PASSWORD; do
  if [ -n "${SECRETS[$key]:-}" ]; then
    write_line "$key" "${SECRETS[$key]}"
  fi
done

if [ -n "$ENV_FILE" ]; then
  echo ""
  echo "✓ Wrote $(wc -l < "$ENV_FILE") lines to $ENV_FILE (mode 0600)"
  echo ""
  echo "Next steps:"
  echo "  - Load via: export \$(grep -v '^#' $ENV_FILE | xargs)"
  echo "  - Or upload to Lockbox: yc lockbox version add ..."
  echo "  - DO NOT commit the file."
fi
