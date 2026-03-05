#!/usr/bin/env bash
set -euo pipefail
# Creates the first ADMIN user via direct SQL.
# Usage: seed-admin.sh <phone> <name>
# Requires: DATABASE_URL, DATABASE_USERNAME, DATABASE_PASSWORD from .env.prod

source /opt/qleex/.env.prod

PHONE="${1:-+79000000000}"
NAME="${2:-Admin}"

psql "${DATABASE_URL//jdbc:postgresql/postgresql}" \
  -U "$DATABASE_USERNAME" \
  -c "
    INSERT INTO users (id, name, role, created_at, updated_at)
    VALUES (gen_random_uuid(), '$NAME', 'ADMIN', now(), now())
    ON CONFLICT DO NOTHING;
  "
echo "Done. Login via /api/v1/auth/phone/request with $PHONE"
echo "Then run: UPDATE users SET phone='$PHONE', role='ADMIN' WHERE name='$NAME';"
