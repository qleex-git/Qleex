# k6 baselines

Auto-committed performance baselines from the quarterly `k6-load.yml`
workflow (one file per ISO week of capture, e.g. `2026-19.json`).

## How it works

1. Quarterly cron in `.github/workflows/k6-load.yml` runs the k6
   scenarios against staging.
2. `load-tests/extract-baseline.sh` aggregates each scenario's
   `--summary-export` JSON into a single normalized baseline file.
3. `load-tests/compare-baseline.sh` diffs the new baseline against the
   most recent file in this directory.
4. If p95 latency on any shared scenario regressed by more than 20% (or
   error rate jumped by more than 0.01), the workflow **fails** —
   no PR opened.
5. Otherwise the workflow opens a PR adding the new baseline to this
   directory. A maintainer reviews and merges; the merged file
   becomes the new comparison anchor.

## Manual baseline capture

Local k6 runs can produce a baseline file too — useful for verifying a
performance fix before next quarter:

```sh
# Run locally against staging (or local dev)
BASE_URL=http://localhost:8080 ./load-tests/k6/run-all.sh
# Aggregate into a baseline
bash load-tests/extract-baseline.sh \
  --input-dir load-tests/results/<TEST_RUN>/ \
  --output    /tmp/local-baseline.json \
  --commit-sha "$(git rev-parse --short HEAD)" \
  --k6-version "$(k6 version | head -n1 | awk '{print $2}')"
# Compare against the latest checked-in baseline
bash load-tests/compare-baseline.sh \
  --current /tmp/local-baseline.json \
  --baselines-dir load-tests/baselines/
```

Don't commit local baselines — they're not from a controlled
environment. Only CI runs against staging produce checked-in
baselines.

## Schema

See the header docstring of `load-tests/extract-baseline.sh` — the
shape is stable and `compare-baseline.sh` depends on it.
