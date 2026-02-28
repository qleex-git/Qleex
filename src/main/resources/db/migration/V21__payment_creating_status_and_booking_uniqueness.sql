-- Phase 4: CREATING status, UNIQUE(booking_id, role), confirmation_url

-- 1. Add CREATING to payments status CHECK
ALTER TABLE payments DROP CONSTRAINT IF EXISTS payments_status_check;
ALTER TABLE payments
    ADD CONSTRAINT payments_status_check
        CHECK (status IN ('CREATING', 'PENDING', 'AUTHORIZED', 'CAPTURED', 'REFUNDED', 'FAILED', 'CANCELED'));

-- 2. UNIQUE(booking_id, role) — one payment per booking+role; prevents duplicate deposits
ALTER TABLE payments
    ADD CONSTRAINT payments_booking_role_unique UNIQUE (booking_id, role);

-- 3. Add confirmation_url column (stored at CREATING → PENDING transition)
ALTER TABLE payments
    ADD COLUMN IF NOT EXISTS confirmation_url TEXT;

-- 4. Index for retry scheduler: find stale CREATING payments efficiently
CREATE INDEX IF NOT EXISTS idx_payments_creating ON payments (created_at)
    WHERE status = 'CREATING';
