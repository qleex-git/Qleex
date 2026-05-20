# db/migration-rollback/

Reverse SQL for Flyway forward-only migrations. **NOT auto-applied** — Flyway
ignores this directory. Files exist as documentation and emergency-rollback
artefacts.

Naming convention: `<original-migration-filename>_rollback.sql`. CONCURRENTLY
migrations also carry a `<...>.sql.conf` with `executeInTransaction=false`.

## When to invoke

1. **Planner regression after index add** — partial indexes rarely make plans
   worse, but if `EXPLAIN ANALYZE` post-deploy shows a slow path that chose
   the new index over a better existing one, drop and reassess.
2. **Constraint violation discovered post-add** — if V57c UNIQUE add accepted
   data and a follow-up read shows duplicates persist (race during dedup),
   drop constraint, re-dedup, re-add.
3. **Migration left in dirty state** — Flyway's `repair` is the primary tool;
   these rollbacks are for cases where forward-failure persisted partial
   schema state and forward-fix is harder than reverse + retry.

## How to apply

```bash
# Read the SQL, understand what's being undone:
cat src/main/resources/db/migration-rollback/V57_01_rollback.sql

# Apply manually via DBA console (psql with admin) — NOT via Flyway:
psql -h <host> -U <admin-role> -d qleex -f src/main/resources/db/migration-rollback/V57_01_rollback.sql

# After applying, mark Flyway state if needed:
# UPDATE flyway_schema_history SET success = false WHERE version = '57.01';
# (be careful — Flyway state surgery requires understanding of forward/repair logic)
```

## Inventory (audit 2026-05-21 fix sweep)

### Wave 1a (V57_01..V57_05) — partial indexes via CONCURRENTLY
- `V57_01_rollback.sql` — drop `idx_notification_deliveries_sent_at_scrub`
- `V57_02_rollback.sql` — drop `idx_notification_deliveries_failed_at_scrub`
- `V57_03_rollback.sql` — drop `idx_notification_deliveries_retryable`
- `V57_04_rollback.sql` — drop `idx_bookings_aftercare`
- `V57_05_rollback.sql` — drop `idx_alert_incidents_acknowledged_by`

### Wave 1b (V57_06, V57_07) — FK changes (CASCADE → SET NULL)
- TBD (next sub-wave)

### Wave 1c (V57_08, V57_09) — UNIQUE on opt-outs
- TBD (next sub-wave)

### Wave 2c (V58) — outbox handler dedup table
- TBD (Wave 2c)
