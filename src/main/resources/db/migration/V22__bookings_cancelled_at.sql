-- V22: add bookings.cancelled_at for precise late-cancellation accounting.
--
-- Why: B-BE-MED (audit 2026-04-18) — countLateCancellationsByClientSince()
-- previously filtered on `updated_at`, which any later mutation (master
-- editing note, reminder flag flip, aftercare timestamps, etc.) could shift.
-- A client who cancelled 45 days ago could re-enter a "past 30 days" window
-- simply because the master added a note, inflating their late-cancel count
-- and triggering trust-score penalties or deposit policy changes.
--
-- Fix: introduce a dedicated nullable `cancelled_at` column that is set once
-- at the moment of cancellation and never mutated afterwards. Backfill from
-- `updated_at` ONLY for rows already marked as cancelled, since updated_at
-- is still our best retrospective approximation.

ALTER TABLE bookings ADD COLUMN cancelled_at TIMESTAMPTZ;

-- Backfill: for every cancelled row copy updated_at as a best-effort proxy.
UPDATE bookings
SET cancelled_at = updated_at
WHERE status = 'CANCELLED' AND cancelled_at IS NULL;

-- Support the late-cancel lookup path (client scoring window queries).
CREATE INDEX IF NOT EXISTS idx_bookings_client_late_cancel_at
    ON bookings (client_id, cancelled_at)
    WHERE is_late_cancellation = TRUE AND cancelled_by = 'CLIENT';
