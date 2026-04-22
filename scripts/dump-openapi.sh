#!/usr/bin/env bash
#
# dump-openapi.sh — regenerate docs/openapi.json from the running backend.
#
# Usage (local):
#   1. docker-compose up -d                      # Postgres + Redis
#   2. ./gradlew bootRun &                       # Start app in background
#   3. scripts/dump-openapi.sh                   # This script
#   4. kill %1                                   # Stop bootRun
#
# In CI this runs inside the same job that already boots the app in the
# background (see .github/workflows/backend-ci.yml → openapi-drift-check).
#
# Why commit the schema at all? The qleex-web repo regenerates its typed
# client from http://localhost:8080/v3/api-docs — if that spec drifts
# silently (e.g. a DTO rename forgot a client update), no-one notices until
# the frontend breaks in prod. Committing docs/openapi.json here + a CI
# diff makes backend-side spec changes loud and reviewable.
#
# Cross-repo canonical form (re-audit N17):
# Both this script and qleex-web/scripts/fetch-openapi.mjs now emit the
# SAME byte-identical canonical JSON: recursive key-sort then
# `json.dumps(..., sort_keys=True, indent=2)` on the Python side /
# `JSON.stringify(sorted, null, 2)` on the JS side. Those two produce
# identical output for the same input because JSON is deterministic
# when keys are sorted. A `diff` between the two committed copies
# across repos is now meaningful (semantic content drift) rather than
# emitter noise.
#
set -euo pipefail

BACKEND_URL="${BACKEND_URL:-http://localhost:8080}"
OUTPUT="${OUTPUT:-docs/openapi.json}"
MAX_WAIT_SECONDS="${MAX_WAIT_SECONDS:-120}"

echo "[openapi-dump] waiting up to ${MAX_WAIT_SECONDS}s for ${BACKEND_URL}/v3/api-docs …"
deadline=$(( $(date +%s) + MAX_WAIT_SECONDS ))
while true; do
  if curl -sSf -o /dev/null "${BACKEND_URL}/v3/api-docs"; then
    break
  fi
  if [ "$(date +%s)" -ge "$deadline" ]; then
    echo "[openapi-dump] backend did not become ready within ${MAX_WAIT_SECONDS}s" >&2
    exit 1
  fi
  sleep 2
done

echo "[openapi-dump] fetching → ${OUTPUT}"
# Springdoc serialises DTO properties in classpath-scan order, which is stable
# within one JVM but varies between process restarts. Canonicalise with a
# recursive key sort so the committed snapshot is deterministic — otherwise
# the CI diff job would flap on every reboot without any real schema change.
RAW_FILE="$(mktemp)"
trap 'rm -f "$RAW_FILE"' EXIT
curl -sSf "${BACKEND_URL}/v3/api-docs" > "$RAW_FILE"
# `python3` resolves to the Microsoft Store stub on Windows without a real install;
# fall back to `python` (Git Bash users typically have pyenv / Anaconda under that name).
PYTHON="$(command -v python3 >/dev/null 2>&1 && python3 -c 'import sys' 2>/dev/null && echo python3 || echo python)"
"$PYTHON" - "$RAW_FILE" "${OUTPUT}" <<'EOF'
import json, sys
def sort_deep(node):
    if isinstance(node, dict):
        return {k: sort_deep(node[k]) for k in sorted(node.keys())}
    if isinstance(node, list):
        return [sort_deep(x) for x in node]
    return node
with open(sys.argv[1], "r", encoding="utf-8") as f:
    spec = json.load(f)
with open(sys.argv[2], "w", encoding="utf-8", newline="\n") as f:
    # sort_keys=True + indent=2 + ensure_ascii=False matches the Node-side
    # JSON.stringify(sorted, null, 2) emitter in qleex-web exactly.
    # Trailing newline for POSIX-friendliness.
    json.dump(sort_deep(spec), f, sort_keys=True, indent=2, ensure_ascii=False)
    f.write("\n")
EOF
echo "[openapi-dump] ✓ wrote $(wc -l < "${OUTPUT}") lines to ${OUTPUT} (canonicalised)"
