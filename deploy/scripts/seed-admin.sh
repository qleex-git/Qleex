#!/usr/bin/env bash
set -euo pipefail
# Seeds the FIRST SUPER_ADMIN (root) — the only staff account that can't be invited.
#
# Creates a SUPER_ADMIN with a VERIFIED EMAIL identity (root can't confirm itself) + a generated
# TEMPORARY password (must be changed on first login). Staff sign in by email+password+email-OTP;
# this is the root bootstrap of that flow. Idempotent: a no-op if the email already exists.
#
# Usage: seed-admin.sh <email> "<Name>" [phone]
#   Example: seed-admin.sh admin@qleex.com "Кирилл"
# Requires: psql + htpasswd (apache2-utils) + openssl; DATABASE_* from /opt/qleex/.env.prod

if [[ $# -lt 2 ]]; then
  echo "Usage: $0 <email> \"<Name>\" [phone]" >&2
  exit 1
fi

EMAIL="$(echo "$1" | tr '[:upper:]' '[:lower:]')"
NAME="$2"
PHONE="${3:-}"

for cmd in psql htpasswd openssl; do
  command -v "$cmd" >/dev/null 2>&1 || { echo "ERROR: '$cmd' not found (htpasswd = apache2-utils)" >&2; exit 1; }
done

source /opt/qleex/.env.prod

[[ "${DATABASE_URL:-}" == jdbc:postgresql://* ]] \
  || { echo "DATABASE_URL must start with jdbc:postgresql://" >&2; exit 1; }
PG_URL="${DATABASE_URL#jdbc:}"; PG_HOSTDB="${PG_URL#postgresql://}"
PG_HOST_PORT="${PG_HOSTDB%%/*}"; PG_DB="${PG_HOSTDB#*/}"; PG_DB="${PG_DB%%\?*}"
PG_PARAMS="${PG_HOSTDB#*\?}"; [[ "$PG_PARAMS" == "$PG_HOSTDB" ]] && PG_PARAMS=""
PG_SSLMODE=""; [[ "$PG_PARAMS" == *"sslmode="* ]] && PG_SSLMODE="?${PG_PARAMS}"

# Strong temp password (changed on first login). Guaranteed upper+lower+digit+special.
TEMP_PW="$(openssl rand -base64 18 | tr -d '\n' | tr '/+' 'Xy')Aa1!"
# Spring BCryptPasswordEncoder accepts $2a$/$2b$/$2y$. htpasswd -B emits $2y$.
PW_HASH="$(htpasswd -bnBC 10 "" "$TEMP_PW" | tr -d ':\n')"

echo "Connecting to ${PG_HOST_PORT}/${PG_DB}…"
read -rp "Seed root SUPER_ADMIN '$NAME' <$EMAIL>? [y/N] " CONFIRM
[[ "${CONFIRM,,}" == "y" ]] || { echo "Aborted." >&2; exit 1; }

export PGPASSWORD="$DATABASE_PASSWORD"
psql "postgresql://${DATABASE_USERNAME}@${PG_HOST_PORT}/${PG_DB}${PG_SSLMODE}" \
  -v ON_ERROR_STOP=1 \
  -v email="$EMAIL" -v name="$NAME" -v phone="$PHONE" -v pwhash="$PW_HASH" \
  <<'SQL'
BEGIN;
-- Idempotent: if an identity with this email already exists, change nothing (never overwrite root).
WITH existing AS (
  SELECT 1 FROM user_auth_identities
  WHERE provider = 'EMAIL' AND provider_user_id = :'email' AND account_context = 'CLIENT'
),
new_user AS (
  -- NB: `users` has no `updated_at` column (see V1__baseline.sql) — only created_at.
  -- Listing it here made the whole seed abort with `column "updated_at" ... does not exist`.
  INSERT INTO users (id, name, role, account_context, status, must_change_password, password_hash, created_at)
  SELECT gen_random_uuid(), :'name', 'SUPER_ADMIN', 'CLIENT', 'ACTIVE', true, :'pwhash', now()
  WHERE NOT EXISTS (SELECT 1 FROM existing)
  RETURNING id
)
INSERT INTO user_auth_identities (id, user_id, provider, provider_user_id, verified, account_context, created_at)
SELECT gen_random_uuid(), id, 'EMAIL', :'email', true, 'CLIENT', now()
FROM new_user;
COMMIT;
SQL

echo ""
echo "✓ Done. If a row was created, the TEMPORARY password is (save it, used once):"
echo ""
echo "    $TEMP_PW"
echo ""
echo "First login: email + this temp password + email-OTP on admin.qleex.com → forced change."
echo "(Re-run is a no-op if $EMAIL already exists — never overwrites the root password.)"
