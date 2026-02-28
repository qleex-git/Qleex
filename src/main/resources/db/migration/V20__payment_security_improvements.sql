-- I13 security review: UNIQUE constraints, webhook retry, refunds table

-- 1. UNIQUE external_id in payments (prevents duplicate externalId bug)
ALTER TABLE payments
    ADD CONSTRAINT payments_external_id_unique UNIQUE (external_id);

-- 2. Deduplication on webhook_events (YooKassa retries must be idempotent)
--    NULL != NULL in SQL UNIQUE — events without external_id are not deduplicated (acceptable)
ALTER TABLE webhook_events
    ADD CONSTRAINT webhook_events_dedup UNIQUE (source, external_id, event_type);

-- 3. Retry fields for webhook_events
ALTER TABLE webhook_events
    ADD COLUMN attempts      INT         NOT NULL DEFAULT 0,
    ADD COLUMN next_retry_at TIMESTAMPTZ;

-- Replace simple unprocessed index with one that supports retry scheduling
DROP INDEX IF EXISTS idx_webhook_events_unprocessed;
CREATE INDEX idx_webhook_events_ready ON webhook_events (received_at)
    WHERE processed_at IS NULL;

-- 4. Refunds audit table
CREATE TABLE refunds (
    id                 UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    payment_id         UUID        NOT NULL REFERENCES payments(id),
    amount_kopecks     INT         NOT NULL,
    provider_refund_id TEXT,
    idempotency_key    UUID        NOT NULL,
    status             TEXT        NOT NULL DEFAULT 'PENDING'
                                   CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_refunds_payment_id ON refunds (payment_id);
