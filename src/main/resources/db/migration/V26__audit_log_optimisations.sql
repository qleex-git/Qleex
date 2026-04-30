-- ───────────────────────────────────────────────────────────────────
-- W3.7 — audit_events optimisations: seq_num + autovacuum + RLS guard
-- ───────────────────────────────────────────────────────────────────
--
-- Three independent improvements bundled into one migration:
--
-- 1. Drop the V1 single-column index — V25 composite (created_at DESC,
--    id DESC) already covers every query path (PG scans indexes in
--    either direction).
--
-- 2. Tune autovacuum for the append-heavy / never-updated workload.
--    Default scale_factor=0.2 means autovacuum waits until 20% of the
--    table is dead/new before kicking — at 1k inserts/sec that's
--    hours of stale stats. Tighten to 5%/2%.
--
-- 3. Introduce seq_num — monotonic IDENTITY column — as the canonical
--    ordering key for the hash chain. Replaces the (created_at, id)
--    tuple. Fixes a real corner case: at sub-microsecond ingest, two
--    events can share `created_at`, and UUID tie-break is arbitrary;
--    the trigger picks the wrong "previous head" and the chain forks.
--    With seq_num assigned at sequence-claim time (before BEFORE-trigger),
--    ordering is strict-total. AuditRepository.findTamperedEvents
--    is updated in lock-step to ORDER BY seq_num.
--
-- Note on `DROP INDEX CONCURRENTLY`: would avoid the brief AccessExclusive
-- on the table, but Flyway wraps each migration in a transaction and
-- CONCURRENTLY can't run inside one. The non-CONCURRENT drop holds the
-- table lock for ~milliseconds — acceptable in a planned deploy window.
-- If audit_events is >10M rows AND the deploy must avoid ANY pause,
-- run V26 with --no-transaction and switch to CONCURRENTLY.

-- ───── 1. Drop redundant V1 index ─────────────────────────────────
DROP INDEX IF EXISTS idx_audit_events_created_at;

-- ───── 2. Autovacuum tuning ───────────────────────────────────────
ALTER TABLE audit_events SET (
  autovacuum_vacuum_scale_factor  = 0.05,
  autovacuum_analyze_scale_factor = 0.02
);

-- ───── 3. seq_num column ──────────────────────────────────────────
-- 3a. Add as nullable BIGINT first; backfill in V25 chain order;
--     promote to NOT NULL + IDENTITY ALWAYS afterwards.
ALTER TABLE audit_events ADD COLUMN seq_num BIGINT;

-- 3b. Backfill: assign seq_num in the EXACT order V25's backfill
--     hashed the chain (`ORDER BY created_at ASC, id ASC`). This
--     keeps every existing prev_hash/current_hash valid under the
--     new ordering semantics — re-running the verifier post-V26
--     produces the same result as pre-V26.
DO $$
DECLARE
  total INT;
BEGIN
  SELECT COUNT(*) INTO total FROM audit_events;
  IF total > 0 THEN
    UPDATE audit_events e
       SET seq_num = ranked.rn
      FROM (
        SELECT id, row_number() OVER (ORDER BY created_at ASC, id ASC) AS rn
          FROM audit_events
      ) AS ranked
     WHERE e.id = ranked.id;
    RAISE NOTICE 'audit_events seq_num backfilled (% rows)', total;
  END IF;
END $$;

-- 3c. NOT NULL + IDENTITY ALWAYS. RESTART value = current MAX + 1
--     so future INSERTs claim from the right sequence head.
ALTER TABLE audit_events ALTER COLUMN seq_num SET NOT NULL;

DO $$
DECLARE
  next_val BIGINT;
BEGIN
  SELECT COALESCE(MAX(seq_num), 0) + 1 INTO next_val FROM audit_events;
  EXECUTE format(
    'ALTER TABLE audit_events ALTER COLUMN seq_num ADD GENERATED ALWAYS AS IDENTITY (RESTART WITH %s)',
    next_val
  );
END $$;

-- 3d. Unique index on seq_num DESC — supports the trigger's
--     ORDER BY seq_num DESC LIMIT 1 head-scan.
CREATE UNIQUE INDEX IF NOT EXISTS idx_audit_events_seq_num
  ON audit_events (seq_num DESC);

-- 3e. Trigger function — replaces V25 version. PostgreSQL evaluates
--     IDENTITY column defaults BEFORE BEFORE-row triggers fire, so
--     NEW.seq_num is already populated. The advisory_xact_lock from
--     V25 still serialises trigger execution per-instance; combined
--     with seq_num as the strict-total-order key, we have:
--       (a) only one trigger runs at a time (advisory lock)
--       (b) committed rows have strictly-monotonic seq_num
--       (c) NEW.prev_hash always points to the row with MAX(seq_num)
--           among already-committed rows
--     No more (created_at, id) tuple ordering — no UUID tie-break.
CREATE OR REPLACE FUNCTION audit_events_hash_chain_fn() RETURNS TRIGGER AS $$
DECLARE
  prev_h TEXT;
BEGIN
  PERFORM pg_advisory_xact_lock(9001001::bigint);

  SELECT current_hash INTO prev_h
    FROM audit_events
   ORDER BY seq_num DESC
   LIMIT 1;

  IF prev_h IS NULL THEN
    prev_h := repeat('0', 64);
  END IF;

  NEW.prev_hash := prev_h;
  NEW.current_hash := encode(
    digest(
      canonical_audit_payload(
        NEW.id, NEW.created_at, NEW.actor_id, NEW.action, NEW.metadata, NEW.prev_hash
      ),
      'sha256'
    ),
    'hex'
  );
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- ───── 4. RLS policy idempotency guard ────────────────────────────
-- pg_dump --schema-only does not always preserve RLS policies across
-- versions; a logical restore (followed by re-applying migrations)
-- would otherwise crash on the V25 CREATE POLICY because the policy
-- name would already exist OR re-create it without the FORCE flag.
-- Wrap each policy in a "create if not exists" DO block.
ALTER TABLE audit_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit_events FORCE ROW LEVEL SECURITY;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_policies
                  WHERE tablename = 'audit_events' AND policyname = 'audit_select_all') THEN
    EXECUTE 'CREATE POLICY audit_select_all ON audit_events FOR SELECT USING (true)';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_policies
                  WHERE tablename = 'audit_events' AND policyname = 'audit_insert_all') THEN
    EXECUTE 'CREATE POLICY audit_insert_all ON audit_events FOR INSERT WITH CHECK (true)';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_policies
                  WHERE tablename = 'audit_events' AND policyname = 'audit_no_update') THEN
    EXECUTE 'CREATE POLICY audit_no_update ON audit_events FOR UPDATE USING (false)';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_policies
                  WHERE tablename = 'audit_events' AND policyname = 'audit_no_delete') THEN
    EXECUTE 'CREATE POLICY audit_no_delete ON audit_events FOR DELETE USING (false)';
  END IF;
END $$;

-- ───── 5. Audit-trail for the migration itself ────────────────────
INSERT INTO audit_events (action, metadata, created_at)
VALUES (
  'AUDIT_HASH_CHAIN_SEQ_NUM_INTRODUCED',
  jsonb_build_object(
    'migration', 'V26',
    'fix', 'UUID tie-breaking at sub-microsecond inserts',
    'autovacuum_scale_factor', 0.05,
    'autoanalyze_scale_factor', 0.02
  ),
  NOW()
);
