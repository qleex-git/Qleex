ALTER TABLE bookings ADD COLUMN completed_at TIMESTAMPTZ;

-- Backfill: for already-completed bookings, use auto_completed_at or updated_at
UPDATE bookings SET completed_at = COALESCE(auto_completed_at, updated_at)
    WHERE status = 'COMPLETED';
