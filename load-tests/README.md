# Load Tests — k6

See [docs/load-test-baseline.md](../docs/load-test-baseline.md) for prerequisites, commands, and baseline metrics.

## Quick start

```bash
# 1. Start backend in e2e profile
./gradlew bootRun --args='--spring.profiles.active=e2e'

# 2. Smoke test (CI-safe: 5 VUs, 30s)
k6 run load-tests/k6/scenarios/smoke.js

# 3. Full suite
./load-tests/k6/run-all.sh

# 4. With Prometheus output
PROM=true ./load-tests/k6/run-all.sh

# 5. Soak test (manual, 30 min)
k6 run load-tests/k6/scenarios/soak.js
```

## Structure

```
k6/
  lib/
    config.js    — BASE_URL, headers, sleep helper, thresholds
    auth.js      — getAccessToken(), authHeaders()
    checks.js    — checkSuccess(), checkStatus(), checkField()
    setup.js     — shared setup() / teardown()
  scenarios/
    catalog.js          — 50 VUs, 2m  — read-heavy catalog
    auth-booking.js     — 20 VUs, 2m  — full booking lifecycle
    concurrent-slots.js — 20 VUs, 30s — GIST EXCLUDE contention test
    smoke.js            — 5 VUs,  30s — CI sanity check
    soak.js             — 20 VUs, 30m — memory leak / connection exhaustion
  run-all.sh     — runs catalog + auth-booking + concurrent-slots
results/         — JSON summaries per run (git-ignored)
```
