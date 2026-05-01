# 0008. Tamper-evident audit log via SHA-256 chain + Row-Level Security

Date: 2026-04-28
Status: Accepted

## Context

`audit_events` records every state-changing action by a real user. For
compliance (152-ФЗ) and forensics, we need:

1. **Append-only**: nobody — including a Postgres superuser — should be able
   to silently rewrite history.
2. **Tamper-evident**: if a row is changed, deleted, or re-inserted, we can
   prove it after the fact.
3. **Forensically anchored**: a single sealed snapshot per day so a PITR
   restore-and-truncate attack can be detected.

A naive append-only table doesn't help — anyone with table-write privilege
can `UPDATE` or `DELETE` and there's no signature to detect it.

## Decision

V25 migration (`audit_hash_chain.sql`) implements a Bitcoin-style hash chain
in the database, plus three Postgres-level safeguards:

1. **Hash chain**. Every row carries `prev_hash` (the prior row's
   `current_hash`) and `current_hash` (`SHA-256` of `canonical_audit_payload(this row)`).
   Both columns are populated by a `BEFORE INSERT` trigger; both are
   `insertable=false, updatable=false` from JPA so the application can't
   touch them. `canonical_audit_payload()` is a SQL function — the verifier
   calls the same function so the bit-exact match is guaranteed.
2. **Strict total order via `seq_num`** (V26). UUIDs at the same microsecond
   `created_at` collide ~1 / 30 min at 1k inserts/sec. `seq_num BIGINT
   GENERATED ALWAYS AS IDENTITY` is the unique chain ordering key; the
   verifier orders by `seq_num` ascending.
3. **RLS + FORCE RLS**. `audit_events` has policies that allow `INSERT` and
   `SELECT` but explicitly deny `UPDATE` and `DELETE`. `FORCE ROW LEVEL
   SECURITY` makes the table-owner subject to the policy too — only a
   superuser bypasses RLS, and the verifier + chain-health gauge catch that
   the next time it runs.
4. **Daily seal** (`AuditHashSealScheduler`, W3.6). 03:30 UTC publishes
   `{date, head_id, head_hash, head_created_at, count_24h}` JSON to a
   private S3 bucket. Boot-time `verifyChainContinuity()` compares live DB
   head against the most recent sealed head — a PITR rollback shows up as
   "live head is older than the seal".
5. **Weekly verifier** (`AuditHashVerifier`, W3.6). Sunday 04:00 UTC
   recomputes the chain via the same `canonical_audit_payload()` and emits
   `audit.chain.tampered{reason="current_hash_mismatch"|"prev_hash_mismatch"}`
   on any divergence. A `AUDIT_CHAIN_TAMPERED` event lands in the chain
   itself (the next verifier sees it).
6. **Daily health gauge** (`AuditChainHealthGauge`, W3.8). Reads
   `pg_class.relrowsecurity`, `pg_class.relforcerowsecurity`, and
   `pg_trigger.tgenabled` once per day; the Prometheus alert
   `AuditChainProtectionDisabled` fires critical if any drops to 0.

Schedulers all flow through `ScheduledJobExecutor` (W3.9) so they're
visible at `/actuator/schedulers` and lock-protected across pods.

## Consequences

**Easier:**
- Forensic question "did anything in audit get tampered with last quarter?"
  is answered by reading the verifier counter time series in Prometheus.
- A PITR break (intentional or accidental) is logged with status `pitr_break_suspected`
  the next time the app starts.

**Harder:**
- Schema migrations on `audit_events` are non-trivial — adding a column
  without breaking the canonical payload requires versioning the SQL
  function (V25 → V26 carries forward unchanged).
- The verifier is a single SELECT with a window function. At 1M rows it's
  ~5-10s. At 10M+ we'll need chunked + last-sealed-head incremental
  verification. Tracked as a I40 enhancement.

**Traded off:**
- The chain is application-level. A Postgres superuser can still
  `ALTER TABLE audit_events DISABLE TRIGGER ALL` and edit, then
  `enable trigger`. The health gauge catches that within 24h. We accepted
  the 24h detection window because superuser access is itself audited
  via Yandex Cloud IAM logs.

## Files

- `src/main/resources/db/migration/V25__audit_hash_chain.sql`
- `src/main/resources/db/migration/V26__audit_seq_num.sql`
- `src/main/kotlin/com/qleex/audit/chain/AuditHashSealScheduler.kt`
- `src/main/kotlin/com/qleex/audit/chain/AuditHashVerifier.kt`
- `src/main/kotlin/com/qleex/audit/chain/AuditChainHealthGauge.kt`
- `deploy/scripts/verify-audit-chain.sh`
- `deploy/scripts/backfill-audit-hash-chain.sql`
- `docs/runbooks/audit-chain-failover.md`
- `docs/runbooks/v25-rollback.md`
