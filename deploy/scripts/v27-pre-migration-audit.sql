-- ───────────────────────────────────────────────────────────────────
-- V27 pre-migration audit (W12.D / audit cleanup ops 2026-04-18 + 2026-05-01)
-- ───────────────────────────────────────────────────────────────────
--
-- V27__sql_audit_fixes.sql adds an EXCLUDE GIST constraint to
-- `salon_master_time_blocks` and DEDUPS overlapping rows in-place
-- (keeping the row with the smallest UUID, dropping the rest).
--
-- DEDUP runs unconditionally — if production has dirty data, V27 will
-- silently delete it. F13 (audit 2026-05-01) flagged this: we must
-- inspect overlap counts BEFORE applying V27 to a real prod database
-- so we know exactly what will be lost.
--
-- This script is READ-ONLY. Run it before `flyway migrate` on any DB
-- that has been live for > 0 days (staging, prod). Save the output
-- with the migration audit trail — if non-zero rows show up, decide
-- per-case whether to investigate the overlaps before letting V27
-- discard them.
--
-- Usage:
--   psql "$DATABASE_URL" -f deploy/scripts/v27-pre-migration-audit.sql \
--     > audit-v27-$(date +%F).txt
--
-- ── 1. Total row count (baseline) ─────────────────────────────────
SELECT 'total_rows' AS metric,
       COUNT(*)::text AS value
FROM salon_master_time_blocks;

-- ── 2. Overlapping pairs that will be deleted ────────────────────
-- Mirrors the DELETE clause in V27 line 60-64:
--   DELETE a USING b WHERE a.salon_master_id = b.salon_master_id
--                      AND a.range && b.range
--                      AND a.id > b.id;
-- A row is deleted iff there exists ANY other row with the same
-- salon_master and overlapping range AND a smaller id.
WITH deletions AS (
  SELECT a.id AS will_delete_id,
         a.salon_master_id,
         a.starts_at,
         a.ends_at,
         b.id AS overlaps_with_id,
         b.starts_at AS overlap_starts_at,
         b.ends_at AS overlap_ends_at
  FROM salon_master_time_blocks a
  JOIN salon_master_time_blocks b
    ON a.salon_master_id = b.salon_master_id
   AND tstzrange(a.starts_at, a.ends_at, '[)')
    && tstzrange(b.starts_at, b.ends_at, '[)')
   AND a.id > b.id
)
SELECT 'rows_to_delete' AS metric,
       COUNT(DISTINCT will_delete_id)::text AS value
FROM deletions;

-- ── 3. Affected salon_master_ids ─────────────────────────────────
SELECT 'salon_masters_with_overlaps' AS metric,
       COUNT(DISTINCT a.salon_master_id)::text AS value
FROM salon_master_time_blocks a
JOIN salon_master_time_blocks b
  ON a.salon_master_id = b.salon_master_id
 AND tstzrange(a.starts_at, a.ends_at, '[)')
  && tstzrange(b.starts_at, b.ends_at, '[)')
 AND a.id <> b.id;

-- ── 4. Detailed report (top 50 overlap pairs) ────────────────────
-- Inspect manually if rows_to_delete > 0. Two rows for the same
-- salon_master with overlapping ranges can be:
--   (a) double-booked time block (legitimate to dedup)
--   (b) replicated row from a botched batch insert (legitimate to dedup)
--   (c) two distinct intentional blocks that happen to share a minute
--       boundary because the half-open `[)` range includes the start
--       but excludes the end (false positive — investigate)
SELECT a.salon_master_id,
       a.id AS will_delete_id,
       a.starts_at,
       a.ends_at,
       b.id AS keeper_id,
       b.starts_at AS keeper_starts_at,
       b.ends_at AS keeper_ends_at
FROM salon_master_time_blocks a
JOIN salon_master_time_blocks b
  ON a.salon_master_id = b.salon_master_id
 AND tstzrange(a.starts_at, a.ends_at, '[)')
  && tstzrange(b.starts_at, b.ends_at, '[)')
 AND a.id > b.id
ORDER BY a.salon_master_id, a.starts_at
LIMIT 50;

-- ── 5. Decision matrix ───────────────────────────────────────────
-- rows_to_delete = 0  → safe to run V27 directly. Proceed.
-- rows_to_delete > 0  → review the output of step (4):
--   • If all pairs look like legitimate duplicates → V27 is OK.
--   • If any pair represents distinct real bookings → STOP, write a
--     compensating cleanup script BEFORE V27. The EXCLUDE GIST
--     constraint will reject those rows on the next concurrent
--     INSERT regardless, but losing both copies in V27 is worse
--     than fixing them up-front.
