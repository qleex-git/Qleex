# Redis down

**Severity default**: SEV2 (degraded — schedulers stop, cache missing, rate-limit may bypass)
**Owner**: ops on-call

## Symptoms

- Alertmanager: backend Redis connection errors, scheduler-lock failures
- Sentry: `RedisConnectionException`, `Could not get a resource from the pool`
- Schedulers (`AuditHashSeal`, `Outbox`, `ReminderScheduler` etc.) stop logging "executed" lines
- Bot polling silently single-instance regression (BotPollerLeaderElection lock unavailable → fail-closed → no polling)

## First 5 minutes (mitigation)

1. **Confirm**:
   ```sh
   redis-cli -h <redis-host> -p 6379 ping
   # PONG = OK; timeout/error = down
   ```
2. **Check YC Managed Redis** console: cluster status, recent maintenance.
3. **Decide fail-open vs fail-closed**. By default `app.scheduler.lock.fail-open=false` — schedulers do NOT run if lock unavailable. This is correct for prod safety (prevents double-fire in multi-VM future).
   - Single-VM Phase 1 with Redis down: schedulers stop running. **Acceptable for short outages** (<30 min). Reminder delivery, audit seal, outbox processing all paused.
   - If outage > 30 min: temporarily set `app.scheduler.lock.fail-open=true` in Lockbox + restart backend → schedulers run unguarded. Acceptable in single-VM (no double-fire risk because there's only one instance). **REVERT immediately when Redis recovers.**
4. **Status page**: `bash deploy/scripts/incident-post.sh --severity sev2 ...`

## Diagnose

| Hypothesis | Evidence |
|---|---|
| YC maintenance | YC Managed Redis → cluster → Maintenance |
| OOM (memory limit hit) | YC monitoring → Redis memory usage; default cluster has 1 GB |
| Network / SG | `redis-cli ping` from VM; if SG was edited recently, check `qleex-prod-redis-sg` |
| TLS cert expired (if managed Redis with TLS) | YC console → cluster → CA cert; renew |
| Backend connection-pool config wrong | Loki `\|= "Lettuce"` for connection errors; check `spring.data.redis.timeout` |

Cache size probe:
```sh
redis-cli -h <host> info memory
# used_memory_human, used_memory_peak_human, mem_fragmentation_ratio
```

## Fix

- **OOM**: scale up Redis tier in YC (online resize ~5 min). Then audit cache TTLs — check `RedisCacheManager` config for entries with no TTL (memory leak).
- **YC maintenance**: wait. Schedulers resume automatically on recovery; outbox catches up.
- **Backend reconnection stuck**: bounce backend container — Lettuce has aggressive auto-reconnect but rarely gets stuck on certain socket states.

## Verify

1. `redis-cli ping` → PONG
2. Backend logs show schedulers resuming: `grep "Scheduled" docker-compose logs backend`
3. Grafana → Resilience dashboard → Redis CB state = CLOSED
4. Outbox lag drains within 15 min of recovery (`outbox_processed_total` rate spikes)
5. **Revert** `app.scheduler.lock.fail-open=true` if you flipped it (Lockbox edit + redeploy)

## Edge case: rate-limit bypass

`RateLimitFilter` uses Redis (Bucket4j) for distributed rate limits. If Redis down:
- **Phase 1 single-VM**: filter falls back to local in-memory bucket (OK, single instance is the source of truth).
- **Phase 2 multi-VM**: rate-limit becomes per-VM, effective limit doubles per IP. Document as known-degradation in incident post; no immediate fix needed for short outage.

## Postmortem

File only if Redis outage >1h OR if scheduler-lag caused user-visible impact (missed reminders, late audit seal, etc.).
