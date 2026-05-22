-- Wave 1a / audit B11: partial index supporting findNeedingAftercare scheduler.
--
-- BookingRepository.findNeedingAftercare (line 519) is called every aftercare
-- scheduler tick:
--   WHERE b.completedAt IS NOT NULL
--     AND b.aftercareSentAt IS NULL
--     AND b.completedAt BETWEEN :windowStart AND :windowEnd
--
-- No index covers (completed_at) on `bookings`. At launch the table is small
-- (<10k rows) so Seq Scan completes in ~10ms, but past ~500k rows the
-- per-tick cost grows linearly and starts contending with the booking write
-- path on the same scheduler thread.
--
-- Partial WHERE clause keeps the index proportional to the eligible slice
-- (completed but aftercare not yet sent — typically 24-72h window of bookings).
--
-- CONCURRENTLY (no AccessExclusiveLock). Idempotent via IF NOT EXISTS.
--
-- Rollback: db/migration-rollback/V57_04_rollback.sql

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_bookings_aftercare
  ON bookings (completed_at)
  WHERE completed_at IS NOT NULL AND aftercare_sent_at IS NULL;

COMMENT ON INDEX idx_bookings_aftercare IS
  'B11 — backs aftercare scheduler findNeedingAftercare; partial excludes already-sent and pending-completion bookings.';
