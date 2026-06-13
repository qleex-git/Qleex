-- V19 (2026-06-13) — indexes backing the Продвижение-hub growth signals in MasterStats.
--
-- getMasterStats now runs three new count queries per call; without these, each is a
-- sequential scan that grows with total booking volume:
--   * countByMasterIdAndSource(master_id, source)  → sharedBookings
--   * countByMasterIdCreatedSince(master_id, created_at >= …) → bookingsLast7d
--   * countMastersBusierSince(created_at >= …, GROUP BY master_id) → top_of_week rank
--
-- (master_id, source): turns the SHARED-attribution count into a pure index lookup
-- (the V12 single-column idx_bookings_source covers ALL masters for a source value).
-- (created_at): supports the 7-day range scan shared by both created-since queries —
-- the trailing-7d working set is small, so master_id is filtered from the heap cheaply.
--
-- Non-concurrent CREATE INDEX (Flyway runs in one tx); prod table is not yet bootstrapped
-- so the brief lock is a non-issue. Additive — no data change.

CREATE INDEX idx_bookings_master_source ON public.bookings (master_id, source);
CREATE INDEX idx_bookings_created_at ON public.bookings (created_at);
