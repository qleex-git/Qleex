# Load Test Baseline

## Prerequisites

- k6 ≥ 0.49 ([install](https://grafana.com/docs/k6/latest/set-up/install-k6/))
- Backend running with `e2e` profile: `./gradlew bootRun --args='--spring.profiles.active=e2e'`
- (Optional) Monitoring stack for Prometheus output: `docker compose --profile monitoring up -d`

## Running tests

```bash
# Smoke (CI-safe: 5 VUs, 30s)
k6 run load-tests/k6/scenarios/smoke.js

# Full suite (catalog + auth-booking + concurrent-slots)
./load-tests/k6/run-all.sh

# Full suite with Prometheus remote write
PROM=true ./load-tests/k6/run-all.sh

# Against a remote server
BASE_URL=http://1.2.3.4:8080 ./load-tests/k6/run-all.sh

# Soak test (manual, 30 min — memory leaks / HikariCP exhaustion)
k6 run load-tests/k6/scenarios/soak.js
```

## Expected metrics

| Scenario | VUs | Duration | p95 target | Error rate |
|---|---|---|---|---|
| smoke | 5 | 30s | <800ms | <1% |
| catalog | 50 | 2m | list<300ms, profile<400ms, slots<500ms | <1% |
| auth-booking | 20 | 2m | <1000ms | <2% |
| concurrent-slots | 20 | 30s | N/A (409 expected) | — |
| soak | 20 | 30m | <600ms | <1% |

## Recording a baseline

After a clean run, copy the summary metrics here:

```
date: 2026-03-05
backend_commit: <sha>
k6_version: 0.49.0
machine: <describe your machine>
db_pool_max: 20
results:
  catalog:   p50=?ms  p95=?ms  p99=?ms  rps=?  errors=?%
  booking:   p50=?ms  p95=?ms  p99=?ms  rps=?  errors=?%
```

Extract from JSON summary:
```bash
cat load-tests/results/<run>/catalog-summary.json | jq '.metrics.http_req_duration.values'
```

## Diagnosing degradation

| Symptom | Where to look |
|---|---|
| p95 rising | HikariCP `db_client_connections_usage` — pool saturation |
| Many 500/503 | GC pauses — JVM heap, G1GC metrics in Grafana |
| Slow slots | `EXPLAIN ANALYZE` on slots query (GIST scan) |
| Redis latency | `cache_gets` + `rate_limit` Redis keys |
| Booking timeout | GIST EXCLUDE contention — expected under high load |
