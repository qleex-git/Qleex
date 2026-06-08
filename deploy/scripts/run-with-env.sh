#!/bin/bash
# run-with-env.sh — load a docker-compose env_file SAFELY, then exec a command.
#
# `.env.prod` is docker-compose env_file format (KEY=VALUE, value is everything
# after the first `=`, NOT shell-quoted). Sourcing it with `. .env.prod` breaks
# on values containing spaces, apostrophes, `$`, etc. (e.g. SMSC_RU_PASSWORD with
# an apostrophe, or a placeholder value with spaces) — which silently broke the
# cold-backup cron + installer test. This loader reads each line literally and
# exports it, so any value is preserved verbatim with no shell interpretation.
#
# Usage: run-with-env.sh /opt/qleex/.env.prod /opt/qleex/deploy/scripts/backup-cold.sh [args…]
set -euo pipefail

ENV_FILE="${1:?usage: run-with-env.sh <env-file> <cmd> [args…]}"
shift
[ -f "$ENV_FILE" ] || { echo "run-with-env: $ENV_FILE not found" >&2; exit 1; }

set -a
while IFS= read -r line || [ -n "$line" ]; do
  case "$line" in
    ''|'#'*) ;;                       # blank / comment
    [A-Za-z_]*=*) export "${line%%=*}=${line#*=}" ;;   # KEY=VALUE, value verbatim
  esac
done < "$ENV_FILE"
set +a

exec "$@"
