-- Payment security hardening: UNIQUE idempotency key + platform fee bounds check

-- 1. Prevent duplicate refund records reaching the payment provider
--    Two concurrent refundDeposit() calls would create two rows with different random UUID keys;
--    this constraint + pessimistic lock in PaymentService eliminate that race.
ALTER TABLE refunds
    ADD CONSTRAINT uq_refunds_idempotency_key UNIQUE (idempotency_key);

-- 2. Enforce platform fee bounds at the DB level (last line of defence if AdminController is bypassed)
ALTER TABLE master_profiles
    ADD CONSTRAINT chk_platform_fee_percent
        CHECK (platform_fee_percent >= 0 AND platform_fee_percent <= 100);
