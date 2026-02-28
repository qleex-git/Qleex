-- V24: Snapshot platform_fee_percent at payment creation time.
-- Ensures fee calculation is stable even if admin changes master's fee after booking.
-- DEFAULT 0 covers existing rows (their fee was already calculated and stored in platform_fee_kopecks).

ALTER TABLE payments
    ADD COLUMN platform_fee_percent_snapshot DECIMAL(5,2) NOT NULL DEFAULT 0;
