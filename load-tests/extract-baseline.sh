#!/usr/bin/env bash
#
# Aggregate k6 per-scenario summary JSONs into a single baseline file.
#
# I47-2 — drives the auto-baseline storage step in `.github/workflows/k6-load.yml`.
# Reads every `*.summary.json` in --input-dir (k6's `--summary-export`
# output, one file per scenario), extracts the keep-or-die metrics
# (p95 / p99 / error rate / iteration count) per scenario, and emits a
# single normalized JSON file at --output. The downstream
# `compare-baseline.sh` step diffs current vs the last committed
# baseline.
#
# Output schema (stable — `compare-baseline.sh` reads it):
#   {
#     "iso_week": "2026-19",
#     "commit_sha": "abc1234",
#     "captured_at": "2026-05-09T10:00:00Z",
#     "k6_version": "0.51.0",
#     "scenarios": {
#       "<name>": {
#         "http_req_duration_ms": {"avg": ..., "p95": ..., "p99": ...},
#         "http_req_failed_rate": 0.001,
#         "iterations": 150
#       }
#     }
#   }
#
# Why this exists separately rather than inline in the workflow:
#   1. Easier to test locally (run the same script on a local k6 run).
#   2. Keeps the workflow YAML readable.
#   3. Format changes go through review here, not buried in CI YAML.
#
# Usage:
#   bash load-tests/extract-baseline.sh \
#     --input-dir k6-results \
#     --output    load-tests/baselines/$(date -u +%G-%V).json \
#     --commit-sha "$GITHUB_SHA" \
#     --k6-version "$(k6 version | head -n1 | awk '{print $2}')"

set -euo pipefail

INPUT_DIR=""
OUTPUT=""
COMMIT_SHA="${GITHUB_SHA:-unknown}"
K6_VERSION=""

while [ $# -gt 0 ]; do
  case "$1" in
    --input-dir)   INPUT_DIR="$2"; shift 2 ;;
    --output)      OUTPUT="$2"; shift 2 ;;
    --commit-sha)  COMMIT_SHA="$2"; shift 2 ;;
    --k6-version)  K6_VERSION="$2"; shift 2 ;;
    --help|-h)
      sed -n '1,/^set -euo/p' "$0" | sed 's/^# \{0,1\}//' | head -n -2
      exit 0
      ;;
    *)
      echo "ERROR: unknown arg $1" >&2
      exit 2
      ;;
  esac
done

if [ -z "$INPUT_DIR" ] || [ -z "$OUTPUT" ]; then
  echo "ERROR: --input-dir and --output are required" >&2
  exit 2
fi

if [ ! -d "$INPUT_DIR" ]; then
  echo "ERROR: --input-dir does not exist: $INPUT_DIR" >&2
  exit 2
fi

if ! command -v jq >/dev/null 2>&1; then
  echo "ERROR: jq required (apt-get install jq / brew install jq)" >&2
  exit 2
fi

ISO_WEEK="$(date -u +%G-%V)"
CAPTURED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

mkdir -p "$(dirname "$OUTPUT")"

# Build the scenarios object incrementally — one jq invocation per
# scenario summary file, accumulating into an object.
SCENARIOS_JSON='{}'
for FILE in "$INPUT_DIR"/*.summary.json; do
  [ -f "$FILE" ] || continue
  SCENARIO_NAME="$(basename "$FILE" .summary.json)"

  # k6 v0.51 summary-export shape: top-level "metrics" map, each metric
  # has "values" with keyed stats. Trend metrics expose "p(95)" /
  # "p(99)"; rate metrics expose "rate"; counter metrics expose "count".
  # Use jq // 0 fallback so absent metrics don't produce nulls.
  SCENARIO_PAYLOAD=$(jq '
    {
      http_req_duration_ms: {
        avg: (.metrics.http_req_duration.values.avg // 0),
        p95: (.metrics.http_req_duration.values["p(95)"] // 0),
        p99: (.metrics.http_req_duration.values["p(99)"] // 0)
      },
      http_req_failed_rate: (.metrics.http_req_failed.values.rate // 0),
      iterations: (.metrics.iterations.values.count // 0)
    }
  ' "$FILE")

  SCENARIOS_JSON=$(jq --argjson payload "$SCENARIO_PAYLOAD" \
                      --arg name "$SCENARIO_NAME" \
                      '. + {($name): $payload}' <<<"$SCENARIOS_JSON")
done

# Compose the final baseline document.
jq -n \
  --arg iso_week "$ISO_WEEK" \
  --arg commit_sha "$COMMIT_SHA" \
  --arg captured_at "$CAPTURED_AT" \
  --arg k6_version "$K6_VERSION" \
  --argjson scenarios "$SCENARIOS_JSON" \
  '{iso_week: $iso_week, commit_sha: $commit_sha, captured_at: $captured_at, k6_version: $k6_version, scenarios: $scenarios}' \
  > "$OUTPUT"

echo "Wrote baseline: $OUTPUT"
echo "Scenarios captured: $(jq -r '.scenarios | keys | join(", ")' "$OUTPUT")"
