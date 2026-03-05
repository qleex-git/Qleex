#!/usr/bin/env bash
set -euo pipefail
# Usage:
#   ./load-tests/k6/run-all.sh                        # local, no Prometheus
#   PROM=true ./load-tests/k6/run-all.sh              # + Prometheus remote write
#   BASE_URL=http://1.2.3.4:8080 ./load-tests/k6/run-all.sh

BASE_URL="${BASE_URL:-http://localhost:8080}"
PROM="${PROM:-false}"
TEST_RUN="$(date +%Y%m%d-%H%M%S)"
RESULTS_DIR="load-tests/results/${TEST_RUN}"
mkdir -p "$RESULTS_DIR"

PROM_ARGS=()
if [[ "$PROM" == "true" ]]; then
  PROM_URL="${K6_PROMETHEUS_RW_SERVER_URL:-http://localhost:9090/api/v1/write}"
  PROM_ARGS=(--out "experimental-prometheus-rw")
  export K6_PROMETHEUS_RW_SERVER_URL="$PROM_URL"
  export K6_PROMETHEUS_RW_TREND_STATS="p(50),p(95),p(99)"
fi

echo "=============================="
echo " Qleex k6 Load Tests"
echo " TEST_RUN: $TEST_RUN"
echo " BASE_URL: $BASE_URL"
echo " PROM:     $PROM"
echo "=============================="

for SCENARIO in catalog auth-booking concurrent-slots; do
  echo ""
  echo "=== [$SCENARIO] starting ==="
  BASE_URL="$BASE_URL" \
    k6 run \
    --tag test_run="$TEST_RUN" \
    "${PROM_ARGS[@]}" \
    --summary-export "${RESULTS_DIR}/${SCENARIO}-summary.json" \
    "load-tests/k6/scenarios/${SCENARIO}.js" \
    || echo "[WARN] $SCENARIO finished with non-zero exit (check thresholds)"
  echo "=== [$SCENARIO] done ==="
done

echo ""
echo "=============================="
echo " Results saved to: $RESULTS_DIR"
echo " To inspect baselines:"
echo "   cat ${RESULTS_DIR}/catalog-summary.json | jq '.metrics.http_req_duration.values'"
echo "=============================="
