#!/usr/bin/env bash
set -euo pipefail
# Usage: wait-health.sh <url> [timeout_seconds=90]
URL="$1"; TIMEOUT="${2:-90}"
end=$(( $(date +%s) + TIMEOUT ))
echo "Waiting for $URL (timeout ${TIMEOUT}s)..."
while [[ $(date +%s) -lt $end ]]; do
  if curl -fsS "$URL" >/dev/null 2>&1; then
    echo "  OK: $URL"
    exit 0
  fi
  sleep 2
done
echo "TIMEOUT: $URL не ответил за ${TIMEOUT}s" >&2
exit 1
