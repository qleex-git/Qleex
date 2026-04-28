-- ───────────────────────────────────────────────────────────────────
-- W3.5 — Tamper-proof audit log (hash chain + RLS)
-- ───────────────────────────────────────────────────────────────────
--
-- Каждая запись audit_events связывается с предыдущей через SHA-256 hash chain:
--   current_hash = SHA256(canonical_payload(NEW) || prev_hash)
--
-- INSERT — разрешён, prev_hash/current_hash вычисляются триггером.
-- UPDATE / DELETE — запрещены через RLS policy (FOR UPDATE/DELETE USING (false)).
-- FORCE ROW LEVEL SECURITY гарантирует что даже table owner не может изменить —
-- НО PostgreSQL superuser ВСЕГДА bypass'ит RLS. App-role (`qleex`) в проде должна быть
-- non-superuser: `SELECT rolsuper FROM pg_roles WHERE rolname='qleex'` → false.
-- Внесено в ops-checklist (см. docs/secrets-rotation.md / I27).
--
-- Concurrency: транзакция-уровневый advisory lock с зарезервированной 64-bit константой
-- (см. lock_id ниже) сериализует inserts чтобы избежать race в prev_hash.
-- Pre-launch объём (~10 events/sec) делает это допустимым; для bulk-import (>>1k/sec)
-- ввести offline-batch-mode который временно отключает trigger через session var.
--
-- **Failover hazard (HA topology)**: advisory lock connection-scoped, не cluster-wide.
-- При master failover (Yandex Managed PG promoting replica) ~15-60s окно где новый primary
-- не имеет lock state. Два pod'а могут одновременно выиграть lock и сделать head-scan,
-- получив одинаковый prev_hash → fork в chain. AuditHashVerifier флагнет один branch как
-- tampered. Recovery procedure: найти fork-точку (две row с одинаковым prev_hash),
-- определить canonical branch через cross-reference с sealed S3 head за этот день,
-- re-hash secondary branch offline. См. docs/runbooks/audit-chain-fork.md (TODO ops).
--
-- Verification: AuditHashVerifier (W3.6) еженедельно делегирует пересчёт SQL'у
-- через `findTamperedEvents` (см. AuditRepository.kt) — bit-exact match гарантирован
-- т.к. обе стороны используют одну и ту же функцию canonical_audit_payload().
--
-- Sealing: AuditHashSealScheduler (W3.6) ежесуточно публикует head в S3 cold bucket.

CREATE EXTENSION IF NOT EXISTS pgcrypto WITH SCHEMA public;

-- 1. Add columns. TEXT с CHECK length=64 предпочтительнее CHAR(64) — последний
--    pad'ит space'ами в некоторых wire-protocol контекстах.
ALTER TABLE audit_events
  ADD COLUMN prev_hash TEXT,
  ADD COLUMN current_hash TEXT,
  ADD CONSTRAINT audit_events_prev_hash_len CHECK (prev_hash IS NULL OR length(prev_hash) = 64),
  ADD CONSTRAINT audit_events_current_hash_len CHECK (current_hash IS NULL OR length(current_hash) = 64);

-- 2. Canonical payload function — единственное определение формата, переиспользуется
--    в backfill, trigger, и findTamperedEvents (через явный SQL fragment).
--    `created_at` форматируется через to_char(... AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"')
--    чтобы получить стабильный, locale-независимый, ISO-8601-совместимый формат.
--    NB: COALESCE на NOT NULL колонках (id, created_at, action) оставлен defensive — если
--    invariant сломается, мы получим detected mismatch, а не tamper-positive.
CREATE OR REPLACE FUNCTION canonical_audit_payload(
  p_id UUID,
  p_created_at TIMESTAMPTZ,
  p_actor_id UUID,
  p_action TEXT,
  p_metadata JSONB,
  p_prev_hash TEXT
) RETURNS TEXT AS $$
  SELECT
    COALESCE(p_id::text, '') ||
    COALESCE(to_char(p_created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), '') ||
    COALESCE(p_actor_id::text, '') ||
    COALESCE(p_action, '') ||
    COALESCE(p_metadata::text, '') ||
    p_prev_hash;
$$ LANGUAGE sql IMMUTABLE;

-- 3. Backfill: только если в таблице есть записи. Для пустого audit_events (новые env'ы) —
--    skip. Для существующих deployments с >100k записей backfill должен выполняться
--    отдельным maintenance скриптом (этот DO блок blocks the table). См. ops-runbook.
DO $$
DECLARE
  rec RECORD;
  prev_h TEXT := repeat('0', 64);
  curr_h TEXT;
  total INT;
BEGIN
  SELECT COUNT(*) INTO total FROM audit_events;
  IF total = 0 THEN
    RAISE NOTICE 'audit_events is empty — backfill skipped';
    RETURN;
  END IF;
  -- WAL/lag thresholds (verified 2026-04 ops review):
  --   100k rows  → ~10s, ~60 MB WAL  — early WARN safety bumper.
  --   500k rows  → ~50s, ~300 MB WAL — replica lag noticeable.
  --   1.5M+ rows → exceeds default max_wal_size=1GB → streaming pause likely.
  -- For >500k rows backfill MUST run from a separate maintenance script with batched commits
  -- (см. scripts/backfill-audit-hash-chain.sql — TODO ops).
  IF total > 100000 THEN
    RAISE WARNING 'audit_events has % rows — backfill will run inline (~%s estimated, ~%MB WAL). '
      'For >500k rows, abort migration and use scripts/backfill-audit-hash-chain.sql instead.',
      total, (total / 10000)::int, (total * 600 / 1024 / 1024)::int;
  END IF;

  FOR rec IN
    SELECT id, created_at, actor_id, action, metadata
      FROM audit_events
      ORDER BY created_at ASC, id ASC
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
  END LOOP;
END $$;

-- 4. Make columns NOT NULL after backfill.
ALTER TABLE audit_events
  ALTER COLUMN prev_hash SET NOT NULL,
  ALTER COLUMN current_hash SET NOT NULL;

-- 5. Index используется trigger'ом для head-scan (created_at DESC, id DESC) — должен
--    существовать ДО CREATE TRIGGER чтобы первый INSERT через trigger был index-backed.
CREATE INDEX IF NOT EXISTS idx_audit_events_chain_head
  ON audit_events (created_at DESC, id DESC);

-- 6. Trigger function — computes prev_hash + current_hash on INSERT.
--    Lock at transaction-level: 64-bit зарезервированная константа, не hashtext().
--    Lock-namespace registry: docs/runbooks/postgres-locks.md (TODO ops).
--      9_001_001 = audit_events_chain
CREATE OR REPLACE FUNCTION audit_events_hash_chain_fn() RETURNS TRIGGER AS $$
DECLARE
  prev_h TEXT;
BEGIN
  -- Tx-level advisory lock с явной 64-bit константой → нет коллизий с hash().
  -- Конкурентные inserts ждут друг друга в этой строке.
  PERFORM pg_advisory_xact_lock(9001001::bigint);

  -- Найти hash последней зафиксированной строки.
  SELECT current_hash INTO prev_h
    FROM audit_events
   ORDER BY created_at DESC, id DESC
   LIMIT 1;

  -- Genesis case: первая запись.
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

-- **Partition caveat**: BEFORE INSERT FOR EACH ROW triggers НЕ автоматически fire на parent
-- table если перейдём на declarative partitioning (PARTITION BY RANGE (created_at)).
-- Каждая child-partition должна получить свой trigger (или использовать STATEMENT-level
-- trigger с table-rewriting hooks). Если когда-то audit_events станет partitioned table —
-- trigger setup нужно повторить per-partition в той же миграции.
DROP TRIGGER IF EXISTS audit_events_hash_chain_trigger ON audit_events;
CREATE TRIGGER audit_events_hash_chain_trigger
  BEFORE INSERT ON audit_events
  FOR EACH ROW
  EXECUTE FUNCTION audit_events_hash_chain_fn();

-- 7. Row-Level Security: запрет UPDATE / DELETE.
ALTER TABLE audit_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE audit_events FORCE ROW LEVEL SECURITY;

-- Existing policies дропаем перед re-create на случай повторного применения в dev.
DROP POLICY IF EXISTS audit_select_all ON audit_events;
DROP POLICY IF EXISTS audit_insert_all ON audit_events;
DROP POLICY IF EXISTS audit_no_update ON audit_events;
DROP POLICY IF EXISTS audit_no_delete ON audit_events;

CREATE POLICY audit_select_all ON audit_events
  FOR SELECT
  USING (true);

CREATE POLICY audit_insert_all ON audit_events
  FOR INSERT
  WITH CHECK (true);

CREATE POLICY audit_no_update ON audit_events
  FOR UPDATE
  USING (false);

CREATE POLICY audit_no_delete ON audit_events
  FOR DELETE
  USING (false);

COMMENT ON TABLE audit_events IS
  '152-ФЗ tamper-evident hash chain (V25). RLS DENY UPDATE/DELETE; FORCE RLS — но '
  'PostgreSQL superuser bypasses RLS, проверь rolsuper=false для app-role.';

-- 8. Audit-trail для самой миграции — пишем в hash chain (триггер сформирует hash).
INSERT INTO audit_events (action, metadata, created_at)
VALUES (
  'AUDIT_HASH_CHAIN_INITIALIZED',
  jsonb_build_object('migration', 'V25', 'method', 'sha256', 'genesis_hash', repeat('0', 64)),
  NOW()
);
