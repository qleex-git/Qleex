#!/usr/bin/env bash
set -euo pipefail
# Creates the first ADMIN user via direct SQL.
# Usage: seed-admin.sh <phone> <name>
# Requires: DATABASE_URL, DATABASE_USERNAME, DATABASE_PASSWORD from .env.prod

if [[ $# -ne 2 ]]; then
  echo "Usage: $0 <phone> <name>" >&2
  echo "  Example: $0 +79001234567 \"Admin\"" >&2
  exit 1
fi

PHONE="$1"
NAME="$2"

command -v psql >/dev/null 2>&1 || { echo "psql not found in PATH" >&2; exit 1; }

source /opt/qleex/.env.prod

[[ "${DATABASE_URL:-}" == jdbc:postgresql://* ]] \
  || { echo "DATABASE_URL must start with jdbc:postgresql://" >&2; exit 1; }

# Strip jdbc: prefix and parse host:port/db and optional query params
PG_URL="${DATABASE_URL#jdbc:}"
# Extract host:port/db (everything between // and ?)
PG_HOSTDB="${PG_URL#postgresql://}"
PG_HOST_PORT="${PG_HOSTDB%%/*}"
PG_DB="${PG_HOSTDB#*/}"; PG_DB="${PG_DB%%\?*}"
PG_PARAMS="${PG_HOSTDB#*\?}"
[[ "$PG_PARAMS" == "$PG_HOSTDB" ]] && PG_PARAMS=""

# Build sslmode arg if present in URL
PG_SSLMODE=""
if [[ "$PG_PARAMS" == *"sslmode="* ]]; then
  PG_SSLMODE="?${PG_PARAMS}"
fi

echo "Connecting to ${PG_HOST_PORT}/${PG_DB}…"

read -rp "Create ADMIN '$NAME' ($PHONE)? [y/N] " CONFIRM
[[ "${CONFIRM,,}" == "y" ]] || { echo "Aborted." >&2; exit 1; }

export PGPASSWORD="$DATABASE_PASSWORD"

psql "postgresql://${DATABASE_USERNAME}@${PG_HOST_PORT}/${PG_DB}${PG_SSLMODE}" \
  -v phone="$PHONE" \
  -v name="$NAME" \
  <<'SQL'
BEGIN;
WITH new_user AS (
  INSERT INTO users (id, name, role, created_at, updated_at)
  VALUES (gen_random_uuid(), :'name', 'ADMIN', now(), now())
  ON CONFLICT DO NOTHING
  RETURNING id
)
INSERT INTO user_auth_identities (id, user_id, provider, provider_user_id, created_at)
SELECT gen_random_uuid(), id, 'PHONE', :'phone', now()
FROM new_user
ON CONFLICT DO NOTHING;
COMMIT;
SQL

echo "Done. Login via /api/v1/auth/phone/request with $PHONE"
