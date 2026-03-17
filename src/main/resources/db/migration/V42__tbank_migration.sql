-- V42: T-Bank migration — new columns for payments, refunds, provider enum extension

-- Payment entity: raw status tracking + provider payment ID
ALTER TABLE payments ADD COLUMN IF NOT EXISTS provider_raw_status TEXT;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS provider_last_error_code TEXT;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS provider_payment_id TEXT;

-- Refund entity: enhanced ledger for T-Bank reconciliation
ALTER TABLE refunds ADD COLUMN IF NOT EXISTS requested_amount_kopecks INT;
ALTER TABLE refunds ADD COLUMN IF NOT EXISTS provider_operation_key TEXT;
ALTER TABLE refunds ADD COLUMN IF NOT EXISTS provider_observed_status TEXT;
ALTER TABLE refunds ADD COLUMN IF NOT EXISTS attempt_no INT NOT NULL DEFAULT 1;
ALTER TABLE refunds ADD COLUMN IF NOT EXISTS resolved_at TIMESTAMPTZ;

-- Extend PaymentProvider CHECK to include TBANK
-- Drop existing constraint and recreate
ALTER TABLE payments DROP CONSTRAINT IF EXISTS chk_payments_provider;
ALTER TABLE payments ADD CONSTRAINT chk_payments_provider
    CHECK (provider IN ('STUB', 'YOOKASSA', 'TBANK', 'STRIPE'));

-- Same for saved_payment_methods provider column
ALTER TABLE saved_payment_methods DROP CONSTRAINT IF EXISTS chk_spm_provider;
ALTER TABLE saved_payment_methods ADD CONSTRAINT chk_spm_provider
    CHECK (provider IN ('STUB', 'YOOKASSA', 'TBANK', 'STRIPE'));

-- Same for card_binding_intents provider column
ALTER TABLE card_binding_intents DROP CONSTRAINT IF EXISTS chk_cbi_provider;
ALTER TABLE card_binding_intents ADD CONSTRAINT chk_cbi_provider
    CHECK (provider IN ('STUB', 'YOOKASSA', 'TBANK', 'STRIPE'));

-- Extend webhook_events source to include TBANK
ALTER TABLE webhook_events DROP CONSTRAINT IF EXISTS chk_webhook_source;
ALTER TABLE webhook_events ADD CONSTRAINT chk_webhook_source
    CHECK (source IN ('YOOKASSA', 'TBANK'));

-- Index for payment lookup by provider_payment_id (T-Bank PaymentId)
CREATE INDEX IF NOT EXISTS idx_payments_provider_payment_id
    ON payments(provider_payment_id)
    WHERE provider_payment_id IS NOT NULL;

-- Index for refund reconciliation by provider_operation_key
CREATE INDEX IF NOT EXISTS idx_refunds_provider_operation_key
    ON refunds(provider_operation_key)
    WHERE provider_operation_key IS NOT NULL;
