#!/usr/bin/env bash
set -euo pipefail
# Prune old Docker images to free disk space.
# Intended to be run weekly via cron:
#   0 3 * * 0 /opt/qleex/deploy/scripts/prune.sh >> /var/log/qleex-prune.log 2>&1

LOG_FILE="/var/log/qleex-prune.log"
TIMESTAMP="$(date -Is)"

{
  echo ""
  echo "========================================"
  echo "[$TIMESTAMP] Docker prune started"
  echo "--- Before ---"
  docker system df

  echo "--- Removing images older than 7 days ---"
  docker image prune -f --filter "until=168h"

  echo "--- Removing dangling images ---"
  docker image prune -f

  echo "--- After ---"
  docker system df

  echo "[$TIMESTAMP] Docker prune finished"
} | tee -a "$LOG_FILE"
