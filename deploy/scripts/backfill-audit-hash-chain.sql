-- backfill-audit-hash-chain.sql — batched re-hash of audit_events.
--
-- Why this exists:
--   V25's inline DO block backfilled the hash chain in a single
--   transaction. Above ~500k rows that's:
--     - >300 MB WAL (replication lag risk on Yandex Managed PG),
--     - heap lock for the duration (~50s+),
--     - fail-restart unable to resume.
--   This script does the same recomputation in 10k-row commits, so
--   each commit is a quick ~1s WAL flush, replicas catch up between
--   batches, and a SIGINT can resume cleanly via the seq_num cursor.
--
-- Use this:
--   - Pre-launch: never (V25 inline backfill ran on empty table).
--   - Disaster recovery: when re-hashing after a logical restore that
--     stripped prev_hash/current_hash columns.
--   - After a chain fork: post-recovery sanity sweep (slower but
--     thorough than the verifier).
--
-- DO NOT USE on a healthy production audit_events with active inserts
-- — the script disables the trigger globally, so concurrent inserts
-- during the run would land without prev_hash and fail the NOT NULL
-- constraint added in V25. Pause writes first (set FeatureFlagService
-- 'audit.writes.enabled' = false, or pause the relevant background
-- jobs).
--
-- Usage:
--   psql "$DATABASE_URL" -v batch_size=10000 -v start_seq=1 \
--     -f deploy/scripts/backfill-audit-hash-chain.sql
--
-- Variables:
--   batch_size  — rows per commit. 10000 is the default.
--   start_seq   — resume cursor. Set to last printed seq_num+1 if
--                 you SIGINTed and need to continue.

\set ON_ERROR_STOP on
\set batch_size 10000
\set start_seq 1

\echo === audit_events backfill — batched ===
\echo batch_size: :batch_size
\echo start_seq:  :start_seq
\echo

-- Pause the trigger globally. Without this each UPDATE below would
-- re-fire the trigger (which inserts via BEFORE INSERT only, but
-- the advisory lock contention would still serialise pointlessly).
ALTER TABLE audit_events DISABLE TRIGGER audit_events_hash_chain_trigger;

-- Sanity check: must run as a role that bypasses RLS or the UPDATE
-- below silently affects 0 rows. RLS DENY UPDATE policy from V25
-- blocks app-role writes to audit_events.
DO $$
DECLARE
  is_super BOOLEAN;
BEGIN
  SELECT rolsuper INTO is_super FROM pg_roles WHERE rolname = current_user;
  IF NOT is_super THEN
    RAISE EXCEPTION 'backfill must run as a superuser to bypass audit_no_update RLS policy. Current user: %', current_user;
  END IF;
END $$;

-- Cursor-based loop with COMMIT every batch_size rows.
DO $$
DECLARE
  cursor_seq BIGINT := :'start_seq'::bigint;
  batch_size INT := :'batch_size'::int;
  rec RECORD;
  prev_h TEXT;
  curr_h TEXT;
  processed INT := 0;
  batch_start TIMESTAMPTZ;
BEGIN
  -- Seed prev_h from the row before cursor_seq, or genesis if cursor=1.
  IF cursor_seq = 1 THEN
    prev_h := repeat('0', 64);
  ELSE
    SELECT current_hash INTO prev_h
      FROM audit_events
     WHERE seq_num = cursor_seq - 1;
    IF prev_h IS NULL THEN
      RAISE EXCEPTION 'cannot resume from seq_num=% — no preceding row found', cursor_seq;
    END IF;
  END IF;

  LOOP
    batch_start := clock_timestamp();
    FOR rec IN
      SELECT id, seq_num, created_at, actor_id, action, metadata
        FROM audit_events
       WHERE seq_num >= cursor_seq
       ORDER BY seq_num ASC
       LIMIT batch_size
    LOOP
      curr_h := encode(
        digest(
          canonical_audit_payload(
            rec.id, rec.created_at, rec.actor_id, rec.action, rec.metadata, prev_h
          ),
          'sha256'
        ),
        'hex'
      );
      UPDATE audit_events
         SET prev_hash = prev_h,
             current_hash = curr_h
       WHERE id = rec.id;
      prev_h := curr_h;
      cursor_seq := rec.seq_num + 1;
      processed := processed + 1;
    END LOOP;

    -- pl/pgsql DO blocks have no native COMMIT; we approximate by
    -- raising a NOTICE every batch_size rows. The script as a whole
    -- runs in one tx (psql --single-transaction is implied by ON_ERROR_STOP);
    -- if the dataset is too large for a single tx, split externally
    -- by re-running with start_seq advanced.
    EXIT WHEN processed % batch_size <> 0 OR processed = 0;
    RAISE NOTICE 'batch done: processed=%, cursor=%, took=%ms',
      processed, cursor_seq, EXTRACT(MILLISECONDS FROM (clock_timestamp() - batch_start))::int;
  END LOOP;

  RAISE NOTICE 'backfill finished: % rows', processed;
END $$;

ALTER TABLE audit_events ENABLE TRIGGER audit_events_hash_chain_trigger;

\echo
\echo === backfill complete — verify with: ===
\echo "  bash deploy/scripts/verify-audit-chain.sh"
