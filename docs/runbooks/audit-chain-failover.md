# Runbook — audit-chain fork after PG failover

> Severity: P1. The audit chain is the 152-ФЗ tamper-evidence
> mechanism; a fork means downstream verifications will alarm and the
> ops team needs to choose a canonical branch and re-hash the loser.

## When this fires

The `audit_chain_tampered_total` counter is incremented by
`AuditHashVerifier` (the weekly Sun 04:00 UTC scheduled job) when it
detects a row whose recomputed `current_hash` doesn't match the
stored value, OR whose `prev_hash` doesn't match the previous row's
`current_hash`. Prometheus rule
`increase(audit_chain_tampered_total[1h]) > 0` (in
`deploy/monitoring/prometheus/rules/system.yml`) fires within one
eval cycle (~30–60s) of the counter incrementing — so paging is
near-immediate after the verifier reports a mismatch, but the
verifier itself only runs weekly.

After a Yandex Managed PostgreSQL failover, the most likely cause is
NOT actual tampering — it's the chain-fork window described in
[db-schema-notes.md](../db-schema-notes.md):

1. Pod-A inserts row N on the old primary, commits. Trigger uses
   `pg_advisory_xact_lock(9001001)` to serialize → row N's
   `prev_hash` correctly points to row N-1's `current_hash`.
2. Replication lag: row N hasn't reached the replica yet.
3. Old primary fails. Replica is promoted.
4. Pod-A reconnects to new primary, retries the insert (assumes
   committed row N never made it). Trigger sees the replica's view of
   the chain (head = row N-2 because replication lag ate row N-1
   too?), inserts what it thinks is row N+1.
5. After the old primary returns and re-syncs, row N from step 1 may
   reappear (depending on Yandex's replication semantics — typically
   it's discarded as a non-replicated commit). If it reappears, you
   have two rows linking to row N-1: the original from step 1 and the
   new one from step 4.

Result: verifier sees a chain link that doesn't recompute correctly,
flags as tampered.

## Diagnosis

```bash
# 1. Pull the alert's affected row IDs from the verifier output.
#    AuditHashVerifier logs INFO at job start with the count of
#    tampered rows; ERROR per row with id + reason. Grep for them.

kubectl logs -l app=qleex-backend --since=1h | grep '\[AUDIT_HASH_VERIFIER\]'

# 2. For each suspect row, find its neighbours by seq_num.
psql "$DATABASE_URL" <<'SQL'
WITH ctx AS (
  SELECT id, seq_num, created_at, prev_hash, current_hash, action
    FROM audit_events
   WHERE id = '<TAMPERED_ID>'
)
SELECT a.seq_num, a.id, a.action, a.prev_hash, a.current_hash,
       a.created_at, lag(a.current_hash) OVER (ORDER BY a.seq_num)
         AS expected_prev_hash
  FROM audit_events a
 WHERE a.seq_num BETWEEN
   (SELECT seq_num - 2 FROM ctx) AND (SELECT seq_num + 2 FROM ctx)
 ORDER BY a.seq_num;
SQL

# 3. Look for two rows pointing at the same prev_hash from different
#    seq_num values — that's the fork signature.
SELECT prev_hash, count(*) AS forks, array_agg(seq_num ORDER BY seq_num)
  FROM audit_events
 GROUP BY prev_hash HAVING count(*) > 1;
```

## Branch selection

The "canonical" branch is the one whose head was sealed to S3 by
`AuditHashSealScheduler` (W3.6). Sealing runs nightly 03:30 UTC and
writes the head's `current_hash` to the cold backup bucket.

```bash
# Pull the most recent seal.
yc storage s3 cp \
  s3://qleex-prod-audit-seal/$(date -u -d 'yesterday' +%Y/%m/%d).json - \
  | jq '.head_id, .head_current_hash, .seq_num'
```

The sealed branch wins. The other branch is the loser and must be
recomputed offline.

## Recovery

1. **Pause writes** to `audit_events` if possible (most callers
   tolerate audit unavailability — verify with the affected service
   owners).

2. **Re-hash the loser branch offline**:

   ```sql
   -- Compute the corrected chain for the loser branch starting from
   -- the canonical fork point. Run inside a transaction; commit only
   -- after spot-checking 5-10 rows.
   BEGIN;

   WITH RECURSIVE rebuilt AS (
     -- Start from the row immediately after the fork on the LOSER side.
     SELECT id, seq_num, created_at, actor_id, action, metadata,
            -- Use the canonical branch's current_hash as the seed
            (SELECT current_hash FROM audit_events
              WHERE id = '<CANONICAL_HEAD_AT_FORK>') AS new_prev_hash
       FROM audit_events
      WHERE id = '<LOSER_FIRST_ROW>'
     UNION ALL
     SELECT a.id, a.seq_num, a.created_at, a.actor_id, a.action, a.metadata,
            encode(digest(canonical_audit_payload(
              r.id, r.created_at, r.actor_id, r.action, r.metadata, r.new_prev_hash
            ), 'sha256'), 'hex')
       FROM audit_events a
       JOIN rebuilt r ON a.seq_num = r.seq_num + 1
   )
   SELECT * FROM rebuilt LIMIT 10;
   -- Inspect the output. If it looks right:

   -- (Pseudocode — actual update needs RLS bypass via superuser session
   --  because audit_no_update policy denies UPDATE. Get a one-shot
   --  superuser token via Yandex Console ops mode, do the update, drop
   --  the token. Audit-trail this entire procedure.)

   COMMIT;
   ```

3. **Re-run the verifier** to confirm the chain is clean.

4. **Postmortem**: file in `qleex-status` with severity `major`. Note
   replication lag at failover time, count of affected rows, recovery
   duration. Cross-reference with Yandex Managed PG failover events.

## Prevention

The proper fix is a cluster-aware lock service. Until Phase 3 HA:

- **Reduce the fork window**: tighten `wal_keep_size` on Yandex
  Managed PG (default 32 MB; bump to 256 MB) so promoted replicas
  have a longer history to catch up before the gap.
- **Synchronous replication**: `synchronous_commit=on` means every
  audit insert blocks until at least one replica acks. Adds ~5ms
  latency per audit insert; eliminates the data-loss-on-failover
  vector for committed rows. Enable on the production cluster via
  Yandex Console.
- **Detection**: this runbook's diagnosis SQL is also wired into the
  weekly verifier — any new fork shows up in the next Sunday run at
  the latest. A more aggressive cadence (every 6h) is one
  `@Scheduled` cron change away if forks become a recurring incident.
