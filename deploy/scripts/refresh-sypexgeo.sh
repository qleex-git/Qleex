#!/usr/bin/env bash
#
# refresh-sypexgeo.sh — download + validate + atomically promote SxGeoCity.dat.
#
# Called by:
#   - install-sypexgeo.sh (initial bootstrap)
#   - /etc/cron.monthly/sypexgeo-update (monthly auto-refresh)
#   - operator manually (`sudo /usr/local/sbin/refresh-sypexgeo.sh`)
#
# Guarantees:
#   - NO apt-get / package mutation. Bootstrap installs deps; refresh is read-only host.
#   - On any failure (network, unzip, malformed file, sanity check) → exit non-zero,
#     existing /etc/sypexgeo/SxGeoCity.dat is preserved untouched.
#   - On success: atomic rename .dat.new → .dat, previous version retained as .dat.previous.
#   - Backend is NOT restarted automatically — readers will see the old DB until next
#     restart. That's intentional: refresh is data-mutation, restart is a deploy concern.
#
# Verification:
#   ls -la /etc/sypexgeo/SxGeoCity.dat            # mtime should be recent
#   ls -la /etc/sypexgeo/SxGeoCity.dat.previous   # last-good copy
#   journalctl -t sypexgeo-update --since=1month  # cron output

set -euo pipefail

DEST_DIR="/etc/sypexgeo"
DEST_FILE="${DEST_DIR}/SxGeoCity.dat"
PREV_FILE="${DEST_DIR}/SxGeoCity.dat.previous"
URL="https://sypexgeo.net/files/SxGeoCity_utf8.zip"

# Sanity bounds (prod .dat is ~21 MB; refuse anything way off).
MIN_SIZE=10000000   # 10 MB
MAX_SIZE=50000000   # 50 MB

if [ ! -d "$DEST_DIR" ]; then
  echo "[refresh] ERROR: ${DEST_DIR} does not exist; run install-sypexgeo.sh first" >&2
  exit 1
fi

tmpdir="$(mktemp -d)"
trap 'rm -rf "$tmpdir"' EXIT

echo "[refresh] downloading from ${URL}..."
if ! curl -fsSL --max-time 300 "$URL" -o "$tmpdir/sxgeo.zip"; then
  echo "[refresh] download failed; keeping current DB" >&2
  exit 1
fi

echo "[refresh] extracting SxGeoCity.dat..."
if ! unzip -j -q "$tmpdir/sxgeo.zip" "SxGeoCity.dat" -d "$tmpdir"; then
  echo "[refresh] unzip failed; keeping current DB" >&2
  exit 1
fi
new_dat="${tmpdir}/SxGeoCity.dat"

if [ ! -s "$new_dat" ]; then
  echo "[refresh] extracted .dat is empty; keeping current DB" >&2
  exit 1
fi

echo "[refresh] validating structure..."

# Size sanity
size=$(stat -c%s "$new_dat" 2>/dev/null || stat -f%z "$new_dat")
if [ "$size" -lt "$MIN_SIZE" ] || [ "$size" -gt "$MAX_SIZE" ]; then
  echo "[refresh] ERROR: suspicious file size ${size} bytes (expected ${MIN_SIZE}..${MAX_SIZE})" >&2
  exit 1
fi

# Magic bytes "SxG" at offset 0
magic=$(head -c 3 "$new_dat")
if [ "$magic" != "SxG" ]; then
  echo "[refresh] ERROR: wrong magic bytes (got '${magic}', expected 'SxG')" >&2
  exit 1
fi

# Type byte at offset 8: 2 = legacy SxGeoCity, 3 = current free SxGeoCity (id
# behind region_seek/country_id — handled by the reader's pack-string offset),
# 12 = GeoIP-licensed City. Anything else → reject.
type_byte=$(dd if="$new_dat" bs=1 count=1 skip=8 2>/dev/null | od -An -tu1 | tr -d ' ')
if [ "$type_byte" != "2" ] && [ "$type_byte" != "3" ] && [ "$type_byte" != "12" ]; then
  echo "[refresh] ERROR: unsupported db type byte ${type_byte} (expected 2, 3, or 12)" >&2
  exit 1
fi

# Charset byte at offset 9: must be 0 (UTF-8). We deliberately don't ship cp1251.
charset_byte=$(dd if="$new_dat" bs=1 count=1 skip=9 2>/dev/null | od -An -tu1 | tr -d ' ')
if [ "$charset_byte" != "0" ]; then
  echo "[refresh] ERROR: unsupported charset ${charset_byte} (expected 0=UTF-8)" >&2
  exit 1
fi

echo "[refresh] validation passed (size=${size}B, type=${type_byte}, charset=${charset_byte})"

# Optional SHA256 pin: set SXGEO_EXPECTED_SHA256 to enforce supply-chain integrity.
# SypexGeo CDN is anonymous and does not publish per-release checksums, so this pin
# is only practical when the operator has verified a known-good download out-of-band.
# Leave unset for automated monthly cron updates (structural validation above suffices).
if [ -n "${SXGEO_EXPECTED_SHA256:-}" ]; then
  actual_sha256=$(sha256sum "$new_dat" | awk '{print $1}')
  if [ "$actual_sha256" != "$SXGEO_EXPECTED_SHA256" ]; then
    echo "[refresh] ERROR: sha256 mismatch — expected=${SXGEO_EXPECTED_SHA256} actual=${actual_sha256}" >&2
    exit 1
  fi
  echo "[refresh] sha256 pin verified (${actual_sha256})"
fi

# Retain previous DB for rollback before promoting.
if [ -f "$DEST_FILE" ]; then
  cp -p "$DEST_FILE" "$PREV_FILE"
  echo "[refresh] retained previous DB at ${PREV_FILE}"
fi

# Atomic install: write to .new then rename — readers see either old or new, never partial.
install -m 0644 "$new_dat" "${DEST_FILE}.new"
mv -f "${DEST_FILE}.new" "$DEST_FILE"

ts=$(date -u +%Y-%m-%dT%H:%M:%SZ)
echo "[refresh] promoted ${DEST_FILE} at ${ts}, size=${size}B"

# Backend will pick up the new DB on its next restart. We don't trigger restart
# from cron — that's an ops decision (deploy windows, traffic patterns).
# The backend runs INSIDE a container, so its host cmdline is a bare `java -jar app.jar`
# with no "qleex" in it — the pgrep alone always reported "not running" and an operator
# reading that would assume the new DB was already picked up (prod audit 2026-07-29:
# the DB had aged past max-age-days and flipped /actuator/health to DOWN for hours).
# Check docker first, keep pgrep as the fallback for bare-metal installs.
if docker ps --filter 'name=qleex-backend' --format '{{.Names}}' 2>/dev/null | grep -q . \
   || pgrep -f 'qleex-backend\|java.*qleex' >/dev/null 2>&1; then
  echo "[refresh] backend is RUNNING — it still serves the OLD DB until restarted:"
  echo "[refresh]   cd /opt/qleex && docker compose --env-file .env.prod -f docker-compose.prod.yml restart backend"
else
  echo "[refresh] backend is not running; new DB ready for startup"
fi
