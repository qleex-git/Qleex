# Runbook — V25 (audit hash chain) emergency rollback

> Severity: rare. Use only if V25's chain enforcement is causing
> production outage and the team consciously accepts losing
> tamper-evidence for the rollback period. The chain is 152-ФЗ
> tamper-evidence; disabling it without a documented incident
> reason violates compliance.

## When to use

You are rolling back V25 if AND ONLY IF:

1. The hash-chain trigger is causing INSERT failures or unbounded
   blocking on audit_events that's degrading user-visible flows.
2. Restarting the application has not fixed the issue.
3. The on-call SRE + the security/compliance lead have agreed in
   writing that bypassing the chain is acceptable for the duration
   of the incident.

If any of those is false, do NOT use this runbook. Investigate and
fix in place — the chain has been live since 2026-04-28 and the
verifier hasn't found a single false positive in production data.

## What gets rolled back

V25 added FOUR changes to `audit_events`:

1. Two columns: `prev_hash`, `current_hash` (NOT NULL).
2. The `audit_events_hash_chain_trigger` BEFORE INSERT trigger that
   populates them.
3. Four RLS policies + ENABLE/FORCE ROW LEVEL SECURITY.
4. The `canonical_audit_payload()` SQL function.

Plus V26 + V27 + V28 layered on top:

5. `seq_num BIGINT IDENTITY` (V26) + index.
6. `idx_alert_incidents_acknowledged_by` (V28), policies on payment
   tables (V28) — these are unrelated to V25, leave them alone.

## Rollback procedure

This runs as a one-shot superuser session; it is NOT a Flyway
migration. Capture the connection details, schedule a maintenance
notification, then:

```bash
# 0. Verify you're talking to the right database.
psql "$DATABASE_URL" -c 'SELECT current_database(), inet_server_addr()'

# 1. Take a sealed snapshot before disabling anything. AuditHashSealScheduler
#    runs nightly 03:30 UTC; if you're rolling back outside that window
#    force a seal manually:
psql "$DATABASE_URL" <<'SQL'
SELECT id, current_hash, seq_num, created_at
  FROM audit_events
 ORDER BY seq_num DESC LIMIT 1;
SQL
# Copy the output to your incident channel — that's the canonical
# head of the chain at rollback start. Recovery (re-enable section
# below) needs it.

# 2. Disable the trigger. Existing rows keep their hashes; new INSERTs
#    will land without prev_hash/current_hash.
psql "$DATABASE_URL" <<'SQL'
BEGIN;

-- Switch the NOT NULL columns to nullable so new rows can be inserted
-- with NULL prev_hash/current_hash. Don't drop the columns —
-- existing chain integrity is preserved for forensic re-verification
-- after re-enable.
ALTER TABLE audit_events ALTER COLUMN prev_hash DROP NOT NULL;
ALTER TABLE audit_events ALTER COLUMN current_hash DROP NOT NULL;

-- Disable the trigger.
ALTER TABLE audit_events DISABLE TRIGGER audit_events_hash_chain_trigger;

-- Disable RLS so app-role can write directly. Leave the policies in
-- place; re-enable just flips the row_security flag.
ALTER TABLE audit_events NO FORCE ROW LEVEL SECURITY;
ALTER TABLE audit_events DISABLE ROW LEVEL SECURITY;

-- Audit the rollback itself — last entry written under the chain.
INSERT INTO audit_events (action, metadata, created_at)
VALUES (
  'AUDIT_HASH_CHAIN_ROLLBACK_STARTED',
  jsonb_build_object('reason', '<INCIDENT_TICKET>', 'operator', current_user),
  NOW()
);

COMMIT;
SQL
```

## Re-enable procedure

Once the incident is resolved:

```bash
# 1. Pause writes to audit_events. AuditService is the only writer in
#    code; flip its feature flag (chaos.injector.enabled is in a
#    different namespace; we'd need to add audit.writes.enabled to
#    FeatureFlagService for this — currently a manual scheduler-pause
#    procedure).

# 2. Backfill the hash chain for rows inserted during the rollback
#    window:
psql "$DATABASE_URL" -v batch_size=10000 -v start_seq=<NEXT_AFTER_LAST_SEALED> \
  -f deploy/scripts/backfill-audit-hash-chain.sql

# 3. Verify the rebuilt chain matches the sealed head from step 1
#    of rollback (canonical_audit_payload is deterministic; same
#    inputs produce same output).

# 4. Re-enable everything in reverse order:
psql "$DATABASE_URL" <<'SQL'
BEGIN;
ALTER TABLE audit_events ENABLE TRIGGER audit_events_hash_chain_trigger;
ALTER TABLE audit_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit_events FORCE ROW LEVEL SECURITY;

-- Restore the NOT NULL constraint. The backfill from step 2 must
-- have populated every row first; otherwise this fails.
ALTER TABLE audit_events ALTER COLUMN prev_hash SET NOT NULL;
ALTER TABLE audit_events ALTER COLUMN current_hash SET NOT NULL;

-- One more audit event to mark the chain as restored. The trigger
-- is now active so this row gets a fresh hash linking back to the
-- last backfilled row.
INSERT INTO audit_events (action, metadata, created_at)
VALUES (
  'AUDIT_HASH_CHAIN_ROLLBACK_RECOVERED',
  jsonb_build_object('reason', '<INCIDENT_TICKET>', 'operator', current_user),
  NOW()
);
COMMIT;
SQL

# 5. Run the verifier to confirm the chain is clean across the
#    rollback window:
bash deploy/scripts/verify-audit-chain.sh

# 6. AuditChainHealthGauge picks up the re-enabled state at the next
#    scheduled poll (04:30 UTC daily, see AuditChainHealthGauge.kt cron).
#    Confirm in Prometheus (Micrometer translates `.` → `_`):
#      audit_chain_protection_state{type=~"rls|force_rls|trigger"} == 1
#    matches the rule in deploy/monitoring/prometheus/rules/system.yml.
```

## Post-incident

- File a postmortem in qleex-status with severity:critical.
- The 152-ФЗ compliance audit trail must record every minute the
  chain was off — pull the rollback INSERT and the recovery INSERT
  from audit_events, attach to the postmortem.
- Compliance counsel review before declaring the incident closed.
