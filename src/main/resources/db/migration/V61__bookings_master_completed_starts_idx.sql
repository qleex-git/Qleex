-- Tier 2 #6 «Налоговая копилка» hardening (DB review HIGH). The revenue SUM
-- (BookingRepository.sumCompletedNetRevenueByMasterBetween) filters
-- master_id + status='COMPLETED' + a starts_at range, and runs twice per /master/tax load.
-- The baseline's (master_id, starts_at) WHERE status <> 'CANCELLED' index serves it but heap-rechecks
-- status; this partial index matches the exact predicate so the SUM is a tight range scan.
-- Non-concurrent CREATE INDEX: the prod DB is not yet bootstrapped (no data to lock) — consistent with
-- the V1 baseline's index policy + Flyway's single-transaction migration.
CREATE INDEX idx_bookings_master_completed_starts
    ON bookings (master_id, starts_at)
    WHERE status = 'COMPLETED';
