# Database down

**Severity default**: SEV1 (full prod outage — backend can't read/write Postgres)
**Owner**: ops on-call

## Symptoms

- Alertmanager: `BackendDown` (2 min) OR `HikariCP connections_pending > 0` critical
- Backend `/actuator/health` returns 503 with `db: DOWN`
- Sentry: `org.postgresql.util.PSQLException: Connection refused` / `terminating connection due to administrator command`
- Yandex Managed PostgreSQL console: cluster status RED or in failover

## First 5 minutes (mitigation)

1. **Confirm**:
   ```sh
   curl -fsS https://api.qleex.com/actuator/health/db
   # Expected if DB up: {"status":"UP"}
   ```
2. **Check Yandex Managed PostgreSQL state**:
   - Console → folder `qleex-prod` → cluster `qleex-prod-pg`
   - Status / Logs tab — failover, restart, manual stop?
3. **If cluster is fine but backend can't connect**:
   - Security group regression — check `qleex-prod-pg-sg` ingress for VM source.
   - SSH to VM:
     ```sh
     pg_isready -h <pg-host> -p 6432 -U qleex
     # If timing out → SG / DNS / network. If "no pg_hba.conf entry" → user/db config.
     ```
4. **If fully down (Phase 1, 1 PG node)**: there is no automatic failover. Engage Yandex support — open priority ticket with cluster ID. Their RTO target ~30 min for managed services.
5. **Read-only fallback**: enable read-only mode flag (Phase 2 — not implemented yet). For Phase 1, the runbook is "wait for Yandex; status page incident".

   ```sh
   # Status page — set incident
   bash deploy/scripts/incident-post.sh \
     --severity sev1 \
     --title "Database unavailable — full outage" \
     --description "Yandex Managed PostgreSQL is offline. ETR pending."
   ```

## Diagnose

| Hypothesis | Evidence |
|---|---|
| YC scheduled maintenance | YC console → Cluster → Maintenance window — check timing |
| Out of disk on PG node | YC monitoring → PG → disk usage; alert `disk_pct > 80` already fires at 80% |
| Connection pool exhausted | Grafana → HikariCP panel; if `active=max, pending>0` for >5min → either backend leak or DB slow |
| Long transaction blocking | If reachable: `SELECT pid, now()-xact_start AS duration, state, query FROM pg_stat_activity WHERE state='active' ORDER BY duration DESC LIMIT 10;` |
| Replication broken (Phase 2) | YC console → cluster → Hosts; replica lag in seconds |
| DNS resolution flap | `dig +short <pg-host>`; nothing or stale IP → DNS issue |

Check connection slots:
```sql
SELECT count(*), state FROM pg_stat_activity WHERE datname='qleex' GROUP BY state;
-- If active+idle in transaction approaches `max_connections`, check pg_stat_activity for stuck queries
```

## Fix

- **YC scheduled maintenance**: nothing to fix; status page update with ETA from YC.
- **Out of disk**: scale up PG disk via YC console (online operation, ~5 min). Then set up retention via `DataRetentionScheduler` for any newly-discovered table.
- **Pool exhausted from leak**: identify offending endpoint via Sentry / Loki, deploy fix or rollback (`deploy-rollback.md`).
- **Long blocking transaction**:
  ```sql
  SELECT pg_terminate_backend(<pid>);
  ```
  Document in postmortem; investigate which code path didn't COMMIT/ROLLBACK.
- **Network/SG regression**: revert recent SG change via `tofu apply` of last known-good state, OR manual fix via YC console.

## Verify

1. `/actuator/health/db` → 200 UP.
2. Manual SQL probe from VM:
   ```sh
   psql "$DATABASE_URL" -c "SELECT 1;"
   ```
3. Booking creation works end-to-end (test account).
4. HikariCP `active` settles back to <50% of max within 5 min of restoration.
5. No new alerts in `#ops-critical` for 30 min.

## Postmortem

ALWAYS file. Database outages are SEV1 with high blast-radius; postmortem must cover:
- Did we have monitoring that should have caught earlier?
- Was failover procedure documented? Was YC support response within their SLO?
- Phase-2 actionable: HA cluster (I18-8) — revisit ROI given outage cost.
