-- db-reviewer finding 2026-05-11: findRebookCandidatesKeyset sorts all COMPLETED
-- bookings by (client_id, master_id, starts_at DESC) for DISTINCT ON on every
-- scheduler tick. Without this index the planner does a full scan of completed
-- bookings for the sort step.
--
-- Partial index on status = 'COMPLETED' keeps the index small and automatically
-- excludes PENDING / CANCELLED / NO_SHOW rows.
--
-- Regular CREATE INDEX (not CONCURRENTLY) is used here so Flyway can wrap it in
-- a transaction. The bookings table is append-heavy but the AccessShareLock held
-- during this build only blocks writers during deploy, which is acceptable at
-- current scale. If the table exceeds ~1M rows before next migration, recreate
-- with CREATE INDEX CONCURRENTLY via DBA console instead.
CREATE INDEX IF NOT EXISTS idx_bookings_rebook_keyset
    ON bookings (client_id, master_id, starts_at DESC)
    WHERE status = 'COMPLETED';
