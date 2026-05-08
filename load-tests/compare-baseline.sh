#!/usr/bin/env bash
#
# Compare a fresh k6 baseline against the last committed one.
#
# I47-2 — gates the auto-baseline PR step in `.github/workflows/k6-load.yml`.
# If p95 latency on any shared scenario degraded by more than the
# threshold (default 20%), exit 1 — the workflow surfaces the
# regression as a failure. If the new run is clean (or strictly
# better), exit 0 and the workflow opens a PR to commit the new
# baseline. If no previous baseline exists yet (first quarterly run),
# exit 0 with a notice — initial baseline establishes itself.
#
# Why p95 specifically: it's the SLO contract metric (`/api/v1/`
# p95 < 500ms target in slo.yml). p99 swings on tail noise; avg hides
# tail issues. p95 is the single number that's worth gating on.
#
# Error rate is checked too — any scenario that started failing on
# > 1% of requests when the baseline had near-0% errors is a
# regression even if latency is fine.
#
# Usage:
#   bash load-tests/compare-baseline.sh \
#     --current  load-tests/baselines/2026-19.json \
#     --previous load-tests/baselines/2026-15.json
#
# Or auto-pick the latest previous baseline:
#   bash load-tests/compare-baseline.sh \
#     --current  k6-results/baseline.json \
#     --baselines-dir load-tests/baselines/
#
# Exit codes:
#   0  — no regression (or first run, no previous to compare)
#   1  — regression detected
#   2  — usage error / file missing / jq missing

set -euo pipefail

CURRENT=""
PREVIOUS=""
BASELINES_DIR=""
THRESHOLD_PCT="${P95_THRESHOLD_PCT:-20}"
ERROR_RATE_DELTA="${ERROR_RATE_DELTA:-0.01}"

while [ $# -gt 0 ]; do
  case "$1" in
    --current)        CURRENT="$2"; shift 2 ;;
    --previous)       PREVIOUS="$2"; shift 2 ;;
    --baselines-dir)  BASELINES_DIR="$2"; shift 2 ;;
    --threshold-pct)  THRESHOLD_PCT="$2"; shift 2 ;;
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

if [ -z "$CURRENT" ]; then
  echo "ERROR: --current required" >&2
  exit 2
fi
if [ ! -f "$CURRENT" ]; then
  echo "ERROR: --current file not found: $CURRENT" >&2
  exit 2
fi

if ! command -v jq >/dev/null 2>&1; then
  echo "ERROR: jq required" >&2
  exit 2
fi

# Resolve --previous from --baselines-dir if not given explicitly. Pick
# the lexically-greatest .json file (filenames are YYYY-WW so lex sort
# == chronological). Skip the current file itself in case it landed in
# the dir already.
if [ -z "$PREVIOUS" ] && [ -n "$BASELINES_DIR" ]; then
  if [ ! -d "$BASELINES_DIR" ]; then
    echo "NOTICE: --baselines-dir does not exist yet: $BASELINES_DIR"
    echo "        First baseline run — nothing to compare against."
    exit 0
  fi
  CURRENT_BASENAME="$(basename "$CURRENT")"
  PREVIOUS=$(find "$BASELINES_DIR" -maxdepth 1 -name '*.json' -not -name "$CURRENT_BASENAME" \
             | sort | tail -n1 || true)
  if [ -z "$PREVIOUS" ]; then
    echo "NOTICE: no prior baseline in $BASELINES_DIR — first run."
    exit 0
  fi
fi

if [ -z "$PREVIOUS" ] || [ ! -f "$PREVIOUS" ]; then
  echo "NOTICE: no previous baseline to compare against — exit clean."
  exit 0
fi

echo "Comparing:"
echo "  current:  $CURRENT  (week $(jq -r '.iso_week' "$CURRENT"))"
echo "  previous: $PREVIOUS  (week $(jq -r '.iso_week' "$PREVIOUS"))"
echo "  threshold: p95 +${THRESHOLD_PCT}%, error rate +${ERROR_RATE_DELTA}"
echo ""

REGRESSIONS=0

# Walk every scenario in `current` that also exists in `previous`.
# `tr -d '\r'` strips CRLF that some platforms (notably jq on Git-Bash
# for Windows) inject — the trailing `\r` would otherwise leak into
# the SCENARIO variable and break every subsequent jq path lookup.
SHARED_SCENARIOS=$(jq -r --slurpfile prev "$PREVIOUS" '
  .scenarios | keys[] as $k
  | select($prev[0].scenarios[$k] != null)
  | $k
' "$CURRENT" | tr -d '\r')

if [ -z "$SHARED_SCENARIOS" ]; then
  echo "NOTICE: no shared scenarios between current and previous baseline — exit clean."
  exit 0
fi

while IFS= read -r SCENARIO; do
  CUR_P95=$(jq -r ".scenarios[\"$SCENARIO\"].http_req_duration_ms.p95" "$CURRENT")
  PREV_P95=$(jq -r ".scenarios[\"$SCENARIO\"].http_req_duration_ms.p95" "$PREVIOUS")
  CUR_ERR=$(jq -r ".scenarios[\"$SCENARIO\"].http_req_failed_rate" "$CURRENT")
  PREV_ERR=$(jq -r ".scenarios[\"$SCENARIO\"].http_req_failed_rate" "$PREVIOUS")

  # All numeric arithmetic via awk — bash can't do floats and this
  # script ships without a python guard. awk is in coreutils everywhere.
  P95_RATIO=$(awk -v cur="$CUR_P95" -v prev="$PREV_P95" \
              'BEGIN { if (prev <= 0) print 1; else printf "%.4f\n", cur / prev }')
  P95_PCT_DELTA=$(awk -v ratio="$P95_RATIO" 'BEGIN { printf "%.1f\n", (ratio - 1) * 100 }')
  ERROR_DELTA=$(awk -v cur="$CUR_ERR" -v prev="$PREV_ERR" \
               'BEGIN { printf "%.4f\n", cur - prev }')

  P95_REGRESSED=$(awk -v ratio="$P95_RATIO" -v thr="$THRESHOLD_PCT" \
                 'BEGIN { print (ratio > (1 + thr / 100)) ? 1 : 0 }')
  ERROR_REGRESSED=$(awk -v delta="$ERROR_DELTA" -v thr="$ERROR_RATE_DELTA" \
                   'BEGIN { print (delta > thr) ? 1 : 0 }')

  STATUS="OK"
  if [ "$P95_REGRESSED" = "1" ] || [ "$ERROR_REGRESSED" = "1" ]; then
    STATUS="REGRESSION"
    REGRESSIONS=$((REGRESSIONS + 1))
  fi

  printf "  %-22s p95: %.0fms -> %.0fms (%+.1f%%)  err: %s -> %s (%+.4f)  %s\n" \
    "$SCENARIO" "$PREV_P95" "$CUR_P95" "$P95_PCT_DELTA" \
    "$PREV_ERR" "$CUR_ERR" "$ERROR_DELTA" "$STATUS"
done <<<"$SHARED_SCENARIOS"

echo ""
if [ "$REGRESSIONS" -gt 0 ]; then
  echo "FAIL: $REGRESSIONS scenario(s) regressed beyond threshold."
  exit 1
fi
echo "PASS: no regressions."
exit 0
