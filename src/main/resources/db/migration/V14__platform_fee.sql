ALTER TABLE master_profiles
    ADD COLUMN platform_fee_percent NUMERIC(5,2) NOT NULL DEFAULT 0;

ALTER TABLE payments
    ADD COLUMN platform_fee_kopecks INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN master_payout_kopecks INTEGER NOT NULL DEFAULT 0;
