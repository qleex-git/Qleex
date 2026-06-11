-- V11 — analytics revenue indexes (2026-06).
--
-- Backs the booking-derived (offline-safe) revenue model added in the admin
-- analytics overhaul. Both indexes are additive and safe to apply to a populated
-- table; the prod bookings table is not yet bootstrapped so a plain CREATE INDEX
-- (no CONCURRENTLY) is correct here — CONCURRENTLY would break Flyway's
-- single-transaction migration execution. If bookings grows large before a future
-- index is needed, switch that migration to executeInTransaction=false.
--
-- 1) Platform-wide realized revenue: SUM(service_price_snapshot_kopecks)
--    WHERE status='COMPLETED', period by completed_at. The existing
--    idx_bookings_aftercare is partial on (aftercare_sent_at IS NULL) and cannot
--    serve this scan, so this is NOT redundant.
CREATE INDEX idx_bookings_completed_revenue
    ON bookings (completed_at)
    WHERE status = 'COMPLETED';

-- 2) Per-client lifetime/period analytics (PerClientQueries, Phase 2):
--    bounded scan for a single client's bookings by status + completion time.
CREATE INDEX idx_bookings_client_completed
    ON bookings (client_id, status, completed_at);
