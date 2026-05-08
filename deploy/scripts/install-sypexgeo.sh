#!/usr/bin/env bash
#
# install-sypexgeo.sh — bootstrap SypexGeo on prod-VM (Yandex Cloud).
#
# What it does (one-shot):
#   1. apt install unzip + curl (refresh script does NOT apt-get)
#   2. mkdir /etc/sypexgeo (mode 0755)
#   3. Run refresh-sypexgeo.sh once for initial download + validation
#   4. Install refresh-sypexgeo.sh to /usr/local/sbin/
#   5. Register /etc/cron.monthly/sypexgeo-update wrapper
#
# Why a separate refresh script:
#   - Cron must be allowed to fail gracefully without re-installing apt deps
#   - Refresh is the idempotent path; install is one-shot
#   - Manual refresh (operator) reuses the same code as cron
#
# No env vars required: SypexGeo CDN is anonymous (BSD license + no signup).
#
# Verification (after run):
#   ls -la /etc/sypexgeo/SxGeoCity.dat                  # 21+ MB, recent mtime
#   curl -s http://localhost:8080/actuator/health/sypexGeo | jq .
#   ll /etc/cron.monthly/sypexgeo-update                # exists, mode 0755
#
# Rollback: see docs/runbooks/geo-rollback.md (provider-flip is fastest).

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEST_DIR="/etc/sypexgeo"
REFRESH_SCRIPT_SRC="${SCRIPT_DIR}/refresh-sypexgeo.sh"
REFRESH_SCRIPT_DST="/usr/local/sbin/refresh-sypexgeo.sh"
CRON_FILE="/etc/cron.monthly/sypexgeo-update"

if [ ! -f "$REFRESH_SCRIPT_SRC" ]; then
  echo "ERROR: $REFRESH_SCRIPT_SRC not found — install-sypexgeo.sh expects refresh-sypexgeo.sh adjacent" >&2
  exit 1
fi

echo "[install-sypexgeo] installing apt deps (one-shot)..."
sudo apt-get update -qq
sudo apt-get install -y unzip curl

echo "[install-sypexgeo] creating ${DEST_DIR}..."
sudo install -d -m 0755 "$DEST_DIR"

echo "[install-sypexgeo] running initial refresh..."
sudo bash "$REFRESH_SCRIPT_SRC"

echo "[install-sypexgeo] installing refresh script to ${REFRESH_SCRIPT_DST}..."
sudo install -m 0755 "$REFRESH_SCRIPT_SRC" "$REFRESH_SCRIPT_DST"

echo "[install-sypexgeo] registering monthly cron at ${CRON_FILE}..."
sudo tee "$CRON_FILE" >/dev/null <<'CRON'
#!/usr/bin/env bash
# Monthly refresh of /etc/sypexgeo/SxGeoCity.dat. Auto-installed by
# install-sypexgeo.sh. Does NOT install packages — refresh-sypexgeo.sh
# only downloads, validates, and atomically promotes.
exec /usr/local/sbin/refresh-sypexgeo.sh 2>&1 | logger -t sypexgeo-update
CRON
sudo chmod 0755 "$CRON_FILE"

echo "[install-sypexgeo] done. Next refresh: monthly cron, or run /usr/local/sbin/refresh-sypexgeo.sh manually."
