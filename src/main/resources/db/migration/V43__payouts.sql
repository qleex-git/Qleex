-- Payment: add capturedAt for payout eligibility window
ALTER TABLE payments ADD COLUMN IF NOT EXISTS captured_at TIMESTAMPTZ;

-- Payout entity
CREATE TABLE payouts (
    id                      UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    payment_id              UUID NOT NULL REFERENCES payments(id),
    master_id               UUID NOT NULL REFERENCES master_profiles(id),
    master_user_id          UUID NOT NULL REFERENCES users(id),

    -- Amount breakdown (snapshot, immutable after creation)
    gross_amount_kopecks    INT NOT NULL,
    platform_fee_kopecks    INT NOT NULL,
    net_amount_kopecks      INT NOT NULL,

    -- Lifecycle
    status                  TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING','PROCESSING','SUCCEEDED','FAILED','CANCELLED')),
    available_at            TIMESTAMPTZ NOT NULL,
    scheduled_at            TIMESTAMPTZ,
    processed_at            TIMESTAMPTZ,

    -- Provider
    provider                TEXT NOT NULL DEFAULT 'STUB'
        CHECK (provider IN ('STUB','TBANK')),
    provider_payout_id      TEXT,
    provider_operation_key  TEXT,
    provider_flow_type      TEXT NOT NULL DEFAULT 'BANK_TRANSFER'
        CHECK (provider_flow_type IN ('BANK_TRANSFER','SELF_EMPLOYED_REGISTRY')),
    provider_batch_id       TEXT,
    provider_correlation_id TEXT,

    -- Retry tracking
    attempt_no              INT NOT NULL DEFAULT 1,
    error_message           TEXT,

    -- Timestamps
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- Constraints
    CONSTRAINT uq_payouts_payment UNIQUE (payment_id),
    CONSTRAINT uq_payouts_provider_key UNIQUE (provider, provider_operation_key)
);

CREATE INDEX idx_payouts_master_id ON payouts(master_id);
CREATE INDEX idx_payouts_master_user_id ON payouts(master_user_id);
CREATE INDEX idx_payouts_status_available ON payouts(status, available_at) WHERE status = 'PENDING';
CREATE INDEX idx_payouts_status_processing ON payouts(status) WHERE status = 'PROCESSING';

-- Extend master_payout_settings with SE + verification fields
ALTER TABLE master_payout_settings ADD COLUMN IF NOT EXISTS inn TEXT;
ALTER TABLE master_payout_settings ADD COLUMN IF NOT EXISTS phone TEXT;
ALTER TABLE master_payout_settings ADD COLUMN IF NOT EXISTS card_number_encrypted TEXT;
ALTER TABLE master_payout_settings ADD COLUMN IF NOT EXISTS bank_account_encrypted TEXT;
ALTER TABLE master_payout_settings ADD COLUMN IF NOT EXISTS bik TEXT;
ALTER TABLE master_payout_settings ADD COLUMN IF NOT EXISTS is_self_employed BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE master_payout_settings ADD COLUMN IF NOT EXISTS verification_status TEXT NOT NULL DEFAULT 'UNVERIFIED'
    CHECK (verification_status IN ('UNVERIFIED','PENDING_REVIEW','VERIFIED','REJECTED'));
ALTER TABLE master_payout_settings ADD COLUMN IF NOT EXISTS verified_at TIMESTAMPTZ;
ALTER TABLE master_payout_settings ADD COLUMN IF NOT EXISTS verification_error TEXT;

-- Update method CHECK to add SELF_EMPLOYED_REGISTRY
ALTER TABLE master_payout_settings DROP CONSTRAINT IF EXISTS chk_payout_method;
ALTER TABLE master_payout_settings DROP CONSTRAINT IF EXISTS master_payout_settings_method_check;
ALTER TABLE master_payout_settings ADD CONSTRAINT chk_payout_method
    CHECK (method IN ('CARD', 'BANK_ACCOUNT', 'SBP'));
