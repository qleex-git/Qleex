-- I13: Payment idempotency keys, PaymentRole, webhook_events inbox

-- Add role and idempotency_key to payments
ALTER TABLE payments
    ADD COLUMN IF NOT EXISTS role TEXT NOT NULL DEFAULT 'DEPOSIT'
        CHECK (role IN ('DEPOSIT', 'REMAINING')),
    ADD COLUMN IF NOT EXISTS idempotency_key UUID,
    ADD CONSTRAINT payments_idempotency_key_unique UNIQUE (idempotency_key);

-- Extend status CHECK to include CANCELED
ALTER TABLE payments DROP CONSTRAINT IF EXISTS payments_status_check;
ALTER TABLE payments
    ADD CONSTRAINT payments_status_check
        CHECK (status IN ('PENDING', 'AUTHORIZED', 'CAPTURED', 'REFUNDED', 'FAILED', 'CANCELED'));

-- Index for reconcile job: find stale PENDING payments efficiently
CREATE INDEX IF NOT EXISTS idx_payments_pending_stale ON payments (created_at)
    WHERE status = 'PENDING';

-- Webhook events inbox
CREATE TABLE webhook_events (
    id           UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    source       TEXT        NOT NULL CHECK (source IN ('YOOKASSA')),
    external_id  TEXT,
    event_type   TEXT        NOT NULL,
    payload      JSONB       NOT NULL,
    received_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    processed_at TIMESTAMPTZ,
    error        TEXT
);

-- Partial index for fast unprocessed event lookup
CREATE INDEX idx_webhook_events_unprocessed ON webhook_events (received_at)
    WHERE processed_at IS NULL;
