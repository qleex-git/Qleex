#!/usr/bin/env bash
set -euo pipefail

STACK_DIR="/opt/qleex"
TARGET_IMAGE="${1:-}"

if [[ -z "$TARGET_IMAGE" ]]; then
  echo "Usage: rollback.sh <full-image-tag>" >&2
  echo "  Example: cr.yandex/<registry>/qleex-backend:<sha>" >&2
  echo ""
  echo "  Last deployments:"
  tail -20 "$STACK_DIR/deployments.log" || true
  exit 1
fi

cd "$STACK_DIR"

CURRENT_IMAGE="$(grep -E '^BACKEND_IMAGE=' .env.prod | cut -d= -f2- || true)"
echo "$(date -Is) [ROLLBACK] $CURRENT_IMAGE -> $TARGET_IMAGE" | tee -a deployments.log

cp .env.prod ".env.prod.bak.$(date +%s)"

[[ -f yc-sa.json ]] && cat yc-sa.json \
  | docker login --username json_key --password-stdin cr.yandex 2>/dev/null

./deploy/scripts/update-env.sh .env.prod BACKEND_IMAGE "$TARGET_IMAGE"
docker compose -f docker-compose.prod.yml pull backend
docker compose -f docker-compose.prod.yml up -d --no-deps --force-recreate backend

if ./deploy/scripts/wait-health.sh "http://127.0.0.1:8080/actuator/health" 90; then
  echo "$(date -Is) [ROLLBACK] OK: $TARGET_IMAGE" | tee -a deployments.log
else
  echo "$(date -Is) [ROLLBACK] FAILED! Check logs: docker compose logs backend" | tee -a deployments.log
  exit 1
fi
