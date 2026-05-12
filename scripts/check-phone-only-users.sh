#!/usr/bin/env bash
#
# Pre-flip lockout audit for the phone-auth feature flag.
#
# When `PHONE_AUTH_ENABLED=true` is flipped OFF, every user whose ONLY auth
# identity is `PHONE` becomes unable to log in: `/api/v1/auth/phone/*` returns
# 404 and there is no alternative path for them. This script counts those
# users so an operator can decide whether a recovery flow is required before
# the flip.
#
# Decision matrix (from docs/runbooks/phone-auth-toggle.md → Pre-flip 1):
#   0           → safe to flip, no lockout
#   1 .. 50     → email each user manually (or via small batch); document
#                 in the toggle PR
#   > 50        → block the flip until one of the recovery paths is in
#                 place (mass email campaign, admin set-email endpoint,
#                 or one-shot phone-bypass token via Telegram bot)
#
# Usage:
#   # Local dev DB (docker-compose):
#   bash scripts/check-phone-only-users.sh
#
#   # Specific DSN (prod, staging):
#   DATABASE_URL='postgres://qleex:***@127.0.0.1:5432/qleex' \
#     bash scripts/check-phone-only-users.sh
#
#   # With `--list` to print individual rows (capped at 200; safe for
#   # operator-eyes-only review when count is small):
#   bash scripts/check-phone-only-users.sh --list
#
#   # JSON output for piping to monitoring / Slack bot:
#   bash scripts/check-phone-only-users.sh --json
#
# Connection precedence:
#   1. $DATABASE_URL (preferred — matches the backend's own env)
#   2. Local docker-compose container `qleex-postgres` (dev fallback)
#
# Exit codes:
#   0 — count == 0 (safe to flip)
#   1 — count > 0 (operator decision required)
#   2 — script error (no DB connection, malformed flags)

set -euo pipefail

MODE="count"   # count | list | json
for arg in "$@"; do
  case "$arg" in
    --list) MODE="list" ;;
    --json) MODE="json" ;;
    -h|--help)
      # Print the header block — stop at the first non-comment line (empty
      # separator before `set -euo pipefail`). Robust against future edits
      # that grow / shrink the help text without touching this line range.
      sed -n '/^# Pre-flip/,/^[^#]/p' "$0" | sed '$d'
      exit 0
      ;;
    *)
      echo "Unknown flag: $arg" >&2
      exit 2
      ;;
  esac
done

readonly LOCKOUT_SQL="
SELECT COUNT(*)::int AS phone_only_count
FROM users u
WHERE NOT EXISTS (
  SELECT 1 FROM user_auth_identities uai
  WHERE uai.user_id = u.id
    AND uai.provider IN ('EMAIL', 'TELEGRAM', 'GOOGLE', 'APPLE')
);
"

readonly LIST_SQL="
SELECT
  u.id,
  COALESCE(u.name, '(no name)') AS name,
  u.role,
  to_char(u.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI') AS created_utc,
  CASE
    WHEN u.telegram_client_chat_id IS NOT NULL OR u.telegram_master_chat_id IS NOT NULL
    THEN 'yes'
    ELSE 'no'
  END AS tg_linked
FROM users u
WHERE NOT EXISTS (
  SELECT 1 FROM user_auth_identities uai
  WHERE uai.user_id = u.id
    AND uai.provider IN ('EMAIL', 'TELEGRAM', 'GOOGLE', 'APPLE')
)
ORDER BY u.created_at DESC
LIMIT 200;
"

# Pick a psql invocation: DSN wins over docker.
if [[ -n "${DATABASE_URL:-}" ]]; then
  PSQL=(psql "$DATABASE_URL")
  CONN_HINT="DATABASE_URL"
elif command -v docker >/dev/null 2>&1 && docker ps --format '{{.Names}}' | grep -q '^qleex-postgres$'; then
  PSQL=(docker exec qleex-postgres psql -U qleex -d qleex)
  CONN_HINT="qleex-postgres docker container"
else
  echo "::error::No DATABASE_URL and no qleex-postgres docker container. Cannot reach a DB." >&2
  echo "Set DATABASE_URL or start docker-compose up -d." >&2
  exit 2
fi

# Count first — cheap, always run.
COUNT=$("${PSQL[@]}" -tA -c "$LOCKOUT_SQL" 2>&1)
if ! [[ "$COUNT" =~ ^[0-9]+$ ]]; then
  echo "::error::psql query failed against $CONN_HINT:" >&2
  echo "$COUNT" >&2
  exit 2
fi

case "$MODE" in
  json)
    printf '{"phone_only_count": %s, "source": "%s"}\n' "$COUNT" "$CONN_HINT"
    ;;
  list)
    echo "Phone-only users (count=$COUNT, source=$CONN_HINT):"
    if [[ "$COUNT" -gt 0 ]]; then
      "${PSQL[@]}" -c "$LIST_SQL"
    fi
    ;;
  count)
    echo "phone_only_count = $COUNT  (source: $CONN_HINT)"
    ;;
esac

if [[ "$COUNT" -eq 0 ]]; then
  [[ "$MODE" == "count" ]] && echo "→ Safe to flip PHONE_AUTH_ENABLED=false. No lockout."
  exit 0
fi

if [[ "$MODE" == "count" ]]; then
  echo "→ $COUNT user(s) will be locked out at the next login when the flag flips OFF." >&2
  echo "  Re-run with --list to inspect rows, then choose a recovery path:" >&2
  echo "  (a) email each user manually, (b) admin set-email endpoint, or" >&2
  echo "  (c) one-shot phone-bypass token via Telegram if telegram_chat_id is linked." >&2
  echo "  Full procedure: docs/runbooks/phone-auth-toggle.md → Pre-flip 1." >&2
fi

exit 1
