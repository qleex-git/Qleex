#!/usr/bin/env bash
#
# Generate a VAPID keypair (RFC 8292) for the Web Push subsystem.
#
# Output:
#   VAPID_PUBLIC_KEY=...   (88-char base64url, 65-byte uncompressed P-256 point)
#   VAPID_PRIVATE_KEY=...  (43-char base64url, 32-byte raw private key)
#   VAPID_SUBJECT=mailto:push@qleex.com
#
# IMPORTANT: VAPID keypair is MEANT TO BE STABLE for the lifetime of
# the deployment. Rotating it invalidates every existing
# `push_subscriptions` row — clients must re-subscribe to get new
# auth tokens. Generate ONCE, store in Lockbox, leave alone.
#
# Re-run only if:
#   - First-time bootstrap (no existing subscriptions to lose)
#   - Confirmed key compromise (rare; private key never leaves Lockbox)
#
# Usage:
#   bash deploy/scripts/gen-vapid.sh                # print to stdout
#   bash deploy/scripts/gen-vapid.sh --env-file .env.vapid
#   bash deploy/scripts/gen-vapid.sh --subject mailto:ops@qleex.com
#
# Strategy:
#   1. If `npx web-push` is available → use it (canonical implementation).
#   2. Else fall back to openssl ECDSA P-256 + base64url encoding.
#
# References:
#   docs/env.prod.example — VAPID_* variables
#   docs/secrets-rotation.md — why VAPID is "generate once" not "rotate"
#   src/main/kotlin/com/qleex/notifications/push/WebPushProperties.kt

set -euo pipefail

ENV_FILE=""
SUBJECT="mailto:push@qleex.com"

while [ $# -gt 0 ]; do
  case "$1" in
    --env-file)
      ENV_FILE="$2"; shift 2 ;;
    --subject)
      SUBJECT="$2"; shift 2 ;;
    --help|-h)
      grep '^#' "$0" | sed 's/^# \?//'
      exit 0 ;;
    *)
      echo "Unknown arg: $1" >&2
      exit 2 ;;
  esac
done

# RFC 4648 §5: base64url is base64 with `+` → `-`, `/` → `_`, no `=` padding.
b64url() {
  base64 | tr -d '\n=' | tr '/+' '_-'
}

if command -v npx >/dev/null 2>&1 && npx --no-install web-push --help >/dev/null 2>&1; then
  STRATEGY="npx web-push"
  RAW=$(npx --no-install web-push generate-vapid-keys 2>/dev/null || true)
  PUBLIC_KEY=$(printf '%s\n' "$RAW" | sed -nE 's/^=*\s*Public Key:\s*//p' | head -1 | tr -d '\r\n ')
  PRIVATE_KEY=$(printf '%s\n' "$RAW" | sed -nE 's/^=*\s*Private Key:\s*//p' | head -1 | tr -d '\r\n ')

  if [ -z "$PUBLIC_KEY" ] || [ -z "$PRIVATE_KEY" ]; then
    echo "WARN: npx web-push did not produce parseable output, falling back to openssl" >&2
    STRATEGY=""
  fi
fi

if [ -z "${STRATEGY:-}" ]; then
  STRATEGY="openssl"

  if ! command -v openssl >/dev/null 2>&1; then
    echo "ERROR: neither 'npx web-push' nor 'openssl' is available." >&2
    echo "Install one of:" >&2
    echo "  npm install -g web-push" >&2
    echo "  apt-get install openssl  /  brew install openssl" >&2
    exit 1
  fi

  TMPDIR_=$(mktemp -d)
  trap 'rm -rf "$TMPDIR_"' EXIT

  # P-256 key (RFC 8292 §2 mandates prime256v1 / P-256).
  openssl ecparam -name prime256v1 -genkey -noout \
    -out "$TMPDIR_/private.pem" 2>/dev/null

  # Private key — 32 bytes raw scalar from PEM. `openssl ec -text`
  # exposes it as colon-separated hex which we strip and decode.
  PRIV_HEX=$(openssl ec -in "$TMPDIR_/private.pem" -text -noout 2>/dev/null \
    | sed -n '/^priv:$/,/^pub:$/p' \
    | grep -v '^priv:$\|^pub:$' \
    | tr -d ' :\n')
  # OpenSSL may emit a leading `00` byte to keep the value positive in
  # ASN.1 — strip it so we always get 32 bytes (64 hex chars).
  if [ ${#PRIV_HEX} -eq 66 ] && [ "${PRIV_HEX:0:2}" = "00" ]; then
    PRIV_HEX="${PRIV_HEX:2}"
  fi
  if [ ${#PRIV_HEX} -ne 64 ]; then
    echo "ERROR: failed to extract 32-byte private key (got ${#PRIV_HEX} hex chars)." >&2
    echo "Falling back manually — install web-push CLI for the canonical path." >&2
    exit 1
  fi
  # shellcheck disable=SC2059,SC2001
  # SC2001: sed needed for `&` back-reference; parameter expansion can't do this.
  PRIVATE_KEY=$(printf "$(echo "$PRIV_HEX" | sed 's/../\\x&/g')" | b64url)

  # Public key — 65-byte uncompressed point (0x04 || X || Y) extracted
  # from the same PEM. `openssl ec -text` prints it as `pub:` block.
  PUB_HEX=$(openssl ec -in "$TMPDIR_/private.pem" -text -noout 2>/dev/null \
    | sed -n '/^pub:$/,/^ASN1 OID:/p' \
    | grep -v '^pub:$\|^ASN1 OID:' \
    | tr -d ' :\n')
  if [ ${#PUB_HEX} -ne 130 ]; then
    echo "ERROR: failed to extract 65-byte public key (got ${#PUB_HEX} hex chars)." >&2
    exit 1
  fi
  # shellcheck disable=SC2059,SC2001
  PUBLIC_KEY=$(printf "$(echo "$PUB_HEX" | sed 's/../\\x&/g')" | b64url)
fi

# Sanity-check encoded lengths (RFC 8292 §3.2 + RFC 4648 §5):
#   Public  = 65 bytes raw → exactly 87 chars b64url (1 padding byte stripped)
#   Private = 32 bytes raw → exactly 43 chars b64url (1 padding byte stripped)
# Anything else means encoding/extraction is wrong — fail hard so the
# bad keys never reach Lockbox.
if [ ${#PUBLIC_KEY} -ne 87 ]; then
  echo "ERROR: VAPID_PUBLIC_KEY length is ${#PUBLIC_KEY}, expected exactly 87 (b64url of 65-byte uncompressed P-256 point)." >&2
  exit 1
fi
if [ ${#PRIVATE_KEY} -ne 43 ]; then
  echo "ERROR: VAPID_PRIVATE_KEY length is ${#PRIVATE_KEY}, expected exactly 43 (b64url of 32-byte raw scalar)." >&2
  exit 1
fi

# ── Output ─────────────────────────────────────────────────────────
write_line() {
  if [ -n "$ENV_FILE" ]; then
    echo "$1" >> "$ENV_FILE"
  else
    echo "$1"
  fi
}

if [ -n "$ENV_FILE" ]; then
  if [ -e "$ENV_FILE" ]; then
    echo "ERROR: $ENV_FILE already exists. Refusing to overwrite." >&2
    echo "VAPID rotation is destructive (invalidates subscriptions) — make sure you want this." >&2
    exit 1
  fi
  : > "$ENV_FILE"
  chmod 0600 "$ENV_FILE"
  write_line "# Generated by gen-vapid.sh on $(date -u +%FT%TZ) using $STRATEGY"
  write_line "# Treat as sensitive; never commit. Rotation invalidates all push subscriptions."
fi

write_line "VAPID_PUBLIC_KEY=$PUBLIC_KEY"
write_line "VAPID_PRIVATE_KEY=$PRIVATE_KEY"
write_line "VAPID_SUBJECT=$SUBJECT"

if [ -n "$ENV_FILE" ]; then
  echo ""
  echo "✓ Wrote 3 VAPID lines to $ENV_FILE (mode 0600, strategy=$STRATEGY)"
  echo ""
  echo "Next steps:"
  echo "  - Upload to Lockbox: yc lockbox version add --secret-name qleex-prod-app-env ..."
  echo "  - Frontend (qleex-web) needs the PUBLIC key only — bake into NEXT_PUBLIC_VAPID_PUBLIC_KEY at build time."
  echo "  - Backend (qleex) needs PUBLIC + PRIVATE + SUBJECT."
  echo "  - DO NOT commit the file."
fi
