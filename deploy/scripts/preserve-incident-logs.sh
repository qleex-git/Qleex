#!/usr/bin/env bash
#
# Preserve docker-compose, journald, and Loki logs around an incident
# for forensic analysis. Output goes to /var/incident/logs-<ts>/ which
# is intentionally outside the docker mount so it survives container
# wipes during recovery.
#
# Usage:
#   bash deploy/scripts/preserve-incident-logs.sh
#   bash deploy/scripts/preserve-incident-logs.sh --since "2026-05-04 12:00"
#   bash deploy/scripts/preserve-incident-logs.sh --since "1 hour ago"
#
# References:
#   docs/runbooks/data-breach.md — first 5-min containment step (3)

set -euo pipefail

SINCE="1 hour ago"
LOKI_URL="${LOKI_URL:-http://localhost:3100}"
COMPOSE_FILE="${COMPOSE_FILE:-docker-compose.prod.yml}"

while [ $# -gt 0 ]; do
  case "$1" in
    --since)
      SINCE="$2"; shift 2 ;;
    --loki)
      LOKI_URL="$2"; shift 2 ;;
    --help|-h)
      grep '^#' "$0" | sed 's/^# \?//'
      exit 0 ;;
    *)
      echo "Unknown arg: $1" >&2
      exit 2 ;;
  esac
done

TS=$(date +%Y%m%d-%H%M%S)
OUT_DIR="/var/incident/logs-${TS}"

if [ "$EUID" -ne 0 ] && [ ! -w "/var/incident" ]; then
  # Fall back to a per-user dir if /var/incident isn't writable.
  OUT_DIR="${HOME}/qleex-incident-logs-${TS}"
fi

mkdir -p "$OUT_DIR"
chmod 0700 "$OUT_DIR"

echo "[preserve] Output dir: $OUT_DIR"
echo "[preserve] Since: $SINCE"

# 1. Docker Compose service logs
if command -v docker >/dev/null 2>&1; then
  echo "[preserve] Capturing docker compose logs..."
  docker compose -f "$COMPOSE_FILE" logs \
    --since "$SINCE" --no-color --timestamps \
    > "$OUT_DIR/docker-compose.log" 2>&1 || true
else
  echo "[preserve] docker not available — skipping compose logs"
fi

# 2. Journald (system + service-level)
if command -v journalctl >/dev/null 2>&1; then
  echo "[preserve] Capturing journald..."
  journalctl --since "$SINCE" --no-pager \
    > "$OUT_DIR/journalctl.log" 2>&1 || true
else
  echo "[preserve] journalctl not available — skipping (non-systemd host?)"
fi

# 3. Loki (if reachable from this host)
if command -v curl >/dev/null 2>&1; then
  if curl -fsS -m 3 "$LOKI_URL/ready" >/dev/null 2>&1; then
    echo "[preserve] Capturing Loki ranges..."
    # Convert SINCE to a Unix nanosecond timestamp via date if possible.
    # On Alpine without GNU date this gracefully falls back to "now-1h".
    START_NS=$(date -d "$SINCE" +%s%N 2>/dev/null || echo "$(($(date +%s) - 3600))000000000")
    END_NS=$(date +%s%N)

    for app in qleex-backend qleex-frontend; do
      curl -fsS \
        --data-urlencode "query={app=\"${app}\"}" \
        --data-urlencode "start=${START_NS}" \
        --data-urlencode "end=${END_NS}" \
        --data-urlencode "limit=5000" \
        "${LOKI_URL}/loki/api/v1/query_range" \
        > "$OUT_DIR/loki-${app}.json" 2>/dev/null || \
        echo "[preserve] Loki query for ${app} failed (continuing)"
    done
  else
    echo "[preserve] Loki at $LOKI_URL not reachable — skipping"
  fi
fi

# 4. Service status snapshot
{
  echo "=== docker compose ps ==="
  docker compose -f "$COMPOSE_FILE" ps 2>/dev/null || true
  echo ""
  echo "=== docker images ==="
  docker images --format 'table {{.Repository}}\t{{.Tag}}\t{{.Digest}}\t{{.CreatedAt}}' 2>/dev/null | head -30 || true
  echo ""
  echo "=== uptime ==="
  uptime || true
  echo ""
  echo "=== free -h ==="
  free -h 2>/dev/null || true
  echo ""
  echo "=== df -h ==="
  df -h
} > "$OUT_DIR/system-snapshot.txt" 2>&1

# 5. Tarball + checksum (for evidence integrity)
TAR="$OUT_DIR.tar.zst"
if command -v zstd >/dev/null 2>&1; then
  tar -cf - -C "$(dirname "$OUT_DIR")" "$(basename "$OUT_DIR")" | zstd -q -19 -o "$TAR"
else
  TAR="$OUT_DIR.tar.gz"
  tar -czf "$TAR" -C "$(dirname "$OUT_DIR")" "$(basename "$OUT_DIR")"
fi

sha256sum "$TAR" > "$TAR.sha256"

echo ""
echo "[preserve] Done."
echo "[preserve] Archive: $TAR"
echo "[preserve] Checksum: $(cat "$TAR.sha256")"
echo ""
echo "Next: copy to safe storage (NOT same VM):"
echo "  scp $TAR <secure-host>:/incident-archive/"
echo "  Or: yc storage cp $TAR s3://qleex-incident-evidence/"
