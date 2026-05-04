# High latency

**Severity default**: SEV2 (degraded UX) → SEV1 if p99 > 5s sustained or booking flow timeout

## Symptoms

- Alertmanager: `HighLatencyP95` (p95 > 500ms over 5m on `/api/v1/`, excluding `/actuator|/v3/api-docs|/swagger-ui`)
- Burn-rate alert: `qleex:http_error_ratio_rate1h > 6×` SLO
- Users report timeouts, "крутится загрузка"
- Sentry trace samples show outlier durations on specific endpoint

## First 5 minutes (mitigation)

1. **Identify the slow endpoint**:
   ```
   # Grafana → "HTTP latency p95 by route" panel
   # OR Loki: sum by (route) (rate({app="qleex-backend"} | json | line_format "{{.duration}}" | unwrap duration [5m]))
   ```
2. **Check JVM heap / GC pressure**:
   - Grafana → JVM dashboard → heap usage, GC time%, thread count
   - Heap > 90% → likely memory leak, will OOM soon
   - GC time > 10% → tune heap or kill biggest allocator
3. **Check downstream**:
   - T-Bank slow-call rate (Resilience dashboard)
   - DB long-running queries (`pg_stat_activity` filtered to >10s)
   - S3/MinIO slow requests
4. **Mitigation options**:
   - **Single hot endpoint**: temporarily disable via feature flag if non-critical (analytics endpoints, sitemap). Booking endpoints — never disable.
   - **Heap exhaustion / GC death-spiral**: bounce backend container. Capture heap dump first if reproducible:
     ```sh
     # SSH to VM
     docker exec -it qleex-backend bash -c \
       'jcmd 1 GC.heap_dump /tmp/heap-$(date +%s).hprof'
     docker cp qleex-backend:/tmp/heap-*.hprof ./
     # Then bounce
     docker compose -f docker-compose.prod.yml restart backend
     ```
   - **DB slow query**: identify via `pg_stat_activity`, EXPLAIN, check missing index.
   - **N+1 query**: temporary fix is to disable / cache the offending endpoint; permanent fix in code review.

## Diagnose

| Symptom | Likely cause | Probe |
|---|---|---|
| One specific route slow | Missing index on a recent query | `EXPLAIN ANALYZE` the offending SQL |
| All routes slow uniformly | DB CPU / pool exhausted | `pg_stat_activity`, HikariCP panel |
| Slowness only at top of hour | Scheduler interference | Grafana scheduler dashboard — check overlap |
| Slowness with tenant pattern | Hot master / salon — N+1 explosion | Loki filter by `userId`, count queries per request |
| Slow only first request after idle | Lazy bean init / connection re-establish | OK if rare; investigate cold-start if frequent |
| Slow during deploy | New code regression | `deploy-rollback.md` |

Thread dump (if backend is responsive):
```sh
curl -fsS https://api.qleex.com/actuator/threaddump | jq . > threads.json
# Look for deadlocks, threads BLOCKED on shared monitor, threads stuck in DB I/O
```

Heap analysis:
```sh
# Memory by class
curl -fsS https://api.qleex.com/actuator/heapdump > heap.hprof
# Open with VisualVM or Eclipse MAT locally
```

## Fix

- **Missing index**: add via Flyway migration `V{N}__hot_endpoint_index.sql` with `CREATE INDEX CONCURRENTLY` (online operation in PG 18); deploy.
- **N+1 query**: code fix (batch fetch, JOIN FETCH); deploy. Hotfix CB by feature flag if available.
- **Connection-pool sizing**: increase `spring.datasource.hikari.maximum-pool-size` from default 10 → 20-30. Watch for PG `max_connections` ceiling.
- **JVM heap exhaustion**: capture heap dump + restart, then code fix. Common causes: unbounded cache, leaked HTTP clients, unbounded list-allocation.
- **Scheduler interference**: SchedulerRegistry shows overlap; reschedule cron times.

## Verify

1. p95 returns to <500ms on the affected route.
2. JVM heap stable post-fix; no OOM in 1h.
3. No new alerts in 30 min.

## Postmortem

If user-visible >15 min OR if root cause is "we missed a slow query in code review" → document for retrospective on review checklist.
