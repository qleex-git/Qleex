-- V23: Data retention indexes, refund reconcile index, prevent duplicate PENDING refunds

-- Index for data retention queries on webhook_events (cleanup by processed_at)
CREATE INDEX idx_webhook_events_processed_at
    ON webhook_events(processed_at) WHERE processed_at IS NOT NULL;

-- Index for refund reconcile (find PENDING by created_at) and retention queries
CREATE INDEX idx_refunds_status_created_at
    ON refunds(status, created_at);

-- Prevent duplicate PENDING refunds for the same payment (Task 5: split-tx safety net)
-- Only one PENDING refund per payment is allowed at any time.
CREATE UNIQUE INDEX uq_refunds_payment_pending
    ON refunds(payment_id) WHERE status = 'PENDING';
