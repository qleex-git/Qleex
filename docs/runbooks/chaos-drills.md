# Chaos Drills (Game Day)

**Severity default**: drill-only — runs against staging.
**Owner**: backend on-call leads, supported by infra-on-call.
**Cadence**: quarterly (Q1, Q2, Q3, Q4 — schedule on the same week as
the k6 load-test cron run; combining the windows keeps the staging
environment "warm-and-traffic'd" only once per quarter).
**Pre-launch**: skip until staging exists; after staging stand-up,
run the first drill within two weeks.

The point of a chaos drill is to convert tacit knowledge ("what if
X dies?") into procedural knowledge ("here is exactly what we do,
in this order, with these commands"). Every drill ends with at least
one improvement filed: a missing alert, a slow recovery step, a
runbook ambiguity, a new metric to add. If a drill produces no
findings, it wasn't ambitious enough.

## Pre-flight (T-7 days)

- [ ] Schedule a 90-min window with backend on-call + at least one
      pair (drill is single-pilot-prone).
- [ ] Announce in `#ops` chat 7 days ahead so any team using staging
      for QA can plan around it.
- [ ] Verify staging is healthy: `bash deploy/scripts/smoke-test.sh
      --base-url https://staging.qleex.com --strict`. If staging is
      red, fix that first; chaos on a broken environment teaches
      nothing.
- [ ] Verify runbook readers can `gh workflow run chaos-drill.yml` —
      auth + branch protection allow it.
- [ ] Pick a scenario from the catalogue below. Don't run all of
      them in one window — depth > breadth.

## Drill catalogue

Each scenario lists what to break, the expected user-visible impact,
and a success criterion. The dispatcher (`.github/workflows/chaos-drill.yml`)
is the single audited entry point — manual `docker stop` etc. should
go through there so the run is logged in Actions for postmortem
review.

### 1. Backend container kill

**Trigger**: `gh workflow run chaos-drill.yml -f scenario=kill-backend`

**Steps** (drill captain):
1. Note the start timestamp (UTC) in the chat thread.
2. Confirm the workflow's `kill-backend` step ran and the docker-compose
   `backend` service status went `down`.
3. Watch `https://staging.qleex.com/api/v1/public/cities` from a
   second terminal — expect 502s for ~10s while nginx hits the dead
   backend, then a recovery once docker-compose's `restart: always`
   policy spins a fresh container.
4. Note the recovery timestamp.

**Success criteria**:
- Recovery within 30s end-to-end (kill → first 200 from /cities).
- `up{job="qleex-backend"}` returned to 1 within 60s in Prometheus.
- Telegram alert (`AlertmanagerInstanceDown` or equivalent) fired
  AND auto-resolved on recovery — both transitions captured.

**Common findings**:
- Healthcheck takes longer than `restart: always` retries → adjust
  `start_period` in `docker-compose.prod.yml`.
- Alertmanager grouping window swallows the auto-resolve → tune in
  `alertmanager.yml.tmpl`.

### 2. Redis kill

**Trigger**: `gh workflow run chaos-drill.yml -f scenario=kill-redis`

**Why**: Redis backs OTP rate limit counters, geo cache, idempotency
keys. Tests fall-through behaviour: the platform must stay usable
(if degraded) without the cache.

**Expected impact**:
- OTP send still works (DB-backed `OtpCodeService`); rate limit
  enforcement temporarily soft (in-memory counters reset per call).
- Geo detection falls back to Moscow default (warmer post-rollout).
- Login flows complete normally.

**Success criteria**:
- No 5xx spike in `http_server_requests_seconds_count{status=~"5.."}`
  beyond +1% over baseline.
- `redis_up == 0` alert fires within 60s.
- After restoring Redis, cache hit rate climbs back to ≥80% within
  10 min (warmup window — depends on traffic level).

**Common findings**:
- A code path missing a `try { redis... } catch { passthrough }` —
  surface in postmortem and patch before next drill.

### 3. PG failover (Phase 2 — managed PG only)

**SKIP** until staging migrates from docker-compose Postgres to
Yandex Managed PG (W6.6 follow-up). docker-compose PG has no
failover semantics — killing it is the same as the backend kill.

**When eligible**: trigger PG primary failover from YC console,
measure RTO from first 5xx to recovery. Target RTO ≤30s for
managed PG (Yandex SLA is 60s).

### 4. Network partition between backend and external API

**Trigger**: `gh workflow run chaos-drill.yml -f scenario=partition-tbank`

**Why**: Resilience4j circuit breakers exist for each external
upstream (TBank / Telegram / SMTP / smsc.ru / TG-Gateway / S3). Drills
verify the CB transitions on a real partition rather than on unit
mocks.

**Expected impact**:
- T-Bank requests fail fast (CallNotPermittedException) once CB
  trips OPEN. Booking-with-payment flow returns a 503 with a
  meaningful error message; payments retry queue picks up later.
- After CB transitions to HALF_OPEN, a small probe-set determines
  recovery.

**Success criteria**:
- CB state metric `resilience4j_circuitbreaker_state{name="tbank"}`
  observably transitions: `closed → open → half_open → closed`.
- No request latency spike beyond the CB's slow-call threshold.
- Grafana resilience dashboard tells the story without log diving.

### 5. JVM OutOfMemoryError simulation

**Trigger**: `gh workflow run chaos-drill.yml -f scenario=oom-backend`
(Forces -Xmx down to a value that triggers OOM under modest load.)

**Why**: validates heap-pressure alert + post-OOM recovery
(crash-dump capture, `cleanCrashDumps` Gradle task working as
expected, alert wakes someone).

**Expected impact**: backend OOMs, crash-dump written to
`/tmp/hs_err_pid*.log`, container restarts, JvmHeapNearLimit alert
fires before the kill, AlertmanagerInstanceDown fires during the
restart window.

**Success criteria**:
- Crash dump captured AND uploaded to S3 cold-backup (verify with
  `aws s3 ls s3://qleex-cold-backups/crash-dumps/`).
- Heap pressure alert fired BEFORE the OOM (warning for the human,
  not just a postmortem signal).
- Recovery automatic via docker-compose restart.

## During the drill

- **One person drives, the rest observe.** The driver runs the
  workflow + watches dashboards; the observers watch alerts +
  user-flow smoke tests.
- **Speak the timeline aloud.** Saying "T+12s, Telegram alert
  arrived" before checking your phone makes the gaps obvious.
- **Don't fix on-the-fly.** If something is broken, file an issue
  and continue the drill. The drill is the discovery; the fix
  comes after.

## Post-drill (T+1 day)

- [ ] Write a postmortem under `docs/postmortems/YYYY-MM-DD-chaos-{scenario}.md`
      using `runbooks/postmortem-template.md`. Even a "everything
      worked" drill is worth recording — it's the success-case
      baseline for the next drill.
- [ ] File at least one improvement issue. Tag it `chaos-finding`.
- [ ] Update this runbook if the drill revealed a step that should
      be standardised.
- [ ] Update the next quarter's drill scenario list — pick one that
      stresses a different subsystem.

## See also

- [`disaster-recovery.md`](disaster-recovery.md) — full-prod-loss
  procedure (chaos drills are *practice* for the disaster runbook).
- [`high-latency.md`](high-latency.md) — useful during drills as the
  "what does normal look like" baseline.
- [`postmortem-template.md`](postmortem-template.md) — fill out
  after every drill.
- `docs/load-test-baseline.md` — run k6 alongside the drill so
  performance regressions during chaos are measurable.
- `.github/workflows/chaos-drill.yml` — the audited entry point.
