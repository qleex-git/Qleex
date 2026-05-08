#!/usr/bin/env bash
#
# CLI helper for the canonical SECRET_ROTATED audit event.
#
# Documented in docs/secrets-rotation.md § Принципы — every secret
# rotation must land on the audit hash chain. This script is the
# operator entry point: run it immediately after the actual rotation
# (e.g. `yc lockbox version add`, JWT key swap, BotFather token revoke)
# so the audit row references the same minute.
#
# Usage:
#   QLEEX_ADMIN_TOKEN=<jwt> \
#     bash deploy/scripts/log-secret-rotation.sh JWT_SECRET "monthly cadence"
#
#   QLEEX_API_BASE_URL=https://staging.qleex.com \
#     QLEEX_ADMIN_TOKEN=<jwt> \
#     bash deploy/scripts/log-secret-rotation.sh OTP_PEPPER "post-incident"
#
# Required env:
#   QLEEX_ADMIN_TOKEN   — JWT for a SUPER_ADMIN user (the only role
#                         carrying LOG_SECRET_ROTATION permission).
#                         Get it via /api/v1/auth/* on a freshly-issued
#                         token or pull from your local browser session.
#
# Optional env:
#   QLEEX_API_BASE_URL  — defaults to https://qleex.com. Override for
#                         staging / local dev. Path /api/v1/... is
#                         appended automatically.
#
# Args:
#   $1  KIND   — UPPER_SNAKE_CASE secret identifier matching backend
#                regex `^[A-Z][A-Z0-9_]{1,63}$` (e.g. JWT_SECRET,
#                OTP_PEPPER, SMSC_RU_APIKEY, SENTRY_AUTH_TOKEN).
#   $2  REASON — optional free-text rationale (≤500 chars). Strongly
#                recommended — typical values: "monthly cadence",
#                "post-launch", "compromise — see incident-2026-…".
#
# Exit codes:
#   0  — audit event recorded (HTTP 200 from backend)
#   1  — recorded request failed (backend rejected or unreachable)
#   2  — usage error (bad args, missing token, malformed KIND)
#
# References:
#   docs/OPS_SECRETS.md
#   docs/secrets-rotation.md
#   src/main/kotlin/com/qleex/admin/AdminController.kt logSecretRotated()

set -euo pipefail

usage() {
  sed -n '1,/^# Exit codes/p' "$0" | sed 's/^# \{0,1\}//'
  exit 2
}

KIND="${1:-}"
REASON="${2:-}"

if [ -z "$KIND" ]; then
  echo "ERROR: missing KIND argument" >&2
  usage
fi

if ! [[ "$KIND" =~ ^[A-Z][A-Z0-9_]{1,63}$ ]]; then
  echo "ERROR: KIND must match ^[A-Z][A-Z0-9_]{1,63}\$ (got: $KIND)" >&2
  echo "       Example: JWT_SECRET, SMSC_RU_APIKEY, SENTRY_AUTH_TOKEN" >&2
  exit 2
fi

if [ ${#REASON} -gt 500 ]; then
  echo "ERROR: REASON longer than 500 chars (got ${#REASON})" >&2
  exit 2
fi

if [ -z "${QLEEX_ADMIN_TOKEN:-}" ]; then
  echo "ERROR: QLEEX_ADMIN_TOKEN env var not set" >&2
  echo "       Acquire a SUPER_ADMIN JWT and re-run." >&2
  exit 2
fi

BASE="${QLEEX_API_BASE_URL:-https://qleex.com}"
URL="${BASE%/}/api/v1/admin/audit/secret-rotated"

# Build JSON body. jq quotes safely if available; fall back to a
# minimal hand-rolled escape for environments without jq (the prod
# VM is provisioned with jq, but ops laptops vary).
build_body() {
  if command -v jq >/dev/null 2>&1; then
    jq -n --arg kind "$KIND" --arg reason "$REASON" '
      if $reason == "" then {kind:$kind} else {kind:$kind, reason:$reason} end
    '
  else
    # Hand-rolled fallback. KIND already matches a strict regex so it
    # contains only [A-Z0-9_] — no escaping needed. REASON may contain
    # arbitrary printable chars; escape backslashes and double quotes.
    local reason_escaped
    reason_escaped=$(printf '%s' "$REASON" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g')
    if [ -z "$REASON" ]; then
      printf '{"kind":"%s"}' "$KIND"
    else
      printf '{"kind":"%s","reason":"%s"}' "$KIND" "$reason_escaped"
    fi
  fi
}

BODY=$(build_body)

# `-w '%{http_code}'` appends the status to stdout AFTER the body so we
# can split the two without a temp file. -s silences progress, -S still
# shows curl errors.
RESPONSE=$(curl -sS -X POST "$URL" \
  -H "Authorization: Bearer $QLEEX_ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d "$BODY" \
  -w $'\n%{http_code}')

HTTP_CODE=$(printf '%s' "$RESPONSE" | tail -n1)
BODY_OUT=$(printf '%s' "$RESPONSE" | sed '$d')

case "$HTTP_CODE" in
  200|201)
    echo "OK: SECRET_ROTATED audit event recorded (kind=$KIND)"
    if [ -n "$REASON" ]; then
      echo "    reason=$REASON"
    fi
    exit 0
    ;;
  401|403)
    echo "ERROR: $HTTP_CODE — admin token rejected. Verify the token belongs to a SUPER_ADMIN" >&2
    echo "       (LOG_SECRET_ROTATION permission) and is not expired." >&2
    echo "       Body: $BODY_OUT" >&2
    exit 1
    ;;
  400|422)
    echo "ERROR: $HTTP_CODE — backend rejected the request shape." >&2
    echo "       Body: $BODY_OUT" >&2
    exit 1
    ;;
  *)
    echo "ERROR: unexpected HTTP $HTTP_CODE from $URL" >&2
    echo "       Body: $BODY_OUT" >&2
    exit 1
    ;;
esac
