-- Wave 2c — per-handler dedup table for outbox replays.
--
-- Without per-handler dedup the all-or-nothing OutboxProcessingService
-- semantic means a single failing handler retries the whole event (all
-- handlers re-fire). Wave 2b.5 made the 6 unsafe handlers idempotent
-- (TelegramDeliveryDedup + entity-level guards), so we can now relax
-- the rollback semantic behind a feature flag: a handler that fails
-- gets retried independently; handlers that already succeeded record
-- their `processed_at` and short-circuit on the next pass.
--
-- The companion feature flag is `app.outbox.per-handler-processing.enabled`,
-- default `false` everywhere until the 7-day staging soak gate passes
-- (see plan §Wave 2c). When the flag is off, OutboxProcessingService runs
-- the existing path and this table is dormant.

SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '60s';

CREATE TABLE outbox_handler_runs (
    outbox_event_id   UUID         NOT NULL REFERENCES outbox_events(id) ON DELETE CASCADE,
    handler_name      TEXT         NOT NULL,
    processed_at      TIMESTAMPTZ,
    attempts          INT          NOT NULL DEFAULT 0,
    last_error        TEXT,
    last_attempted_at TIMESTAMPTZ,
    PRIMARY KEY (outbox_event_id, handler_name)
);

-- Partial index for the retry-scan path: "find rows that still need
-- work for a given event". Postgres can satisfy the lookup by
-- handler_name without scanning processed rows.
CREATE INDEX idx_outbox_handler_runs_unprocessed
    ON outbox_handler_runs (outbox_event_id)
    WHERE processed_at IS NULL;

-- Operational view: "stuck handlers" — rows that have retried at least
-- DEAD_LETTER_THRESHOLD-1 times without completing. Used by
-- docs/runbooks/outbox-partial-failure.md to diagnose, by alerts to
-- page, and (later) by a sweeper to dead-letter the parent event.
CREATE INDEX idx_outbox_handler_runs_stuck
    ON outbox_handler_runs (attempts DESC, last_attempted_at)
    WHERE processed_at IS NULL AND attempts >= 5;

COMMENT ON TABLE outbox_handler_runs IS
    'Wave 2c per-handler dedup. One row per (outbox_event_id, handler_name). processed_at IS NOT NULL means the handler succeeded; on replay the handler short-circuits. NULL processed_at + attempts > 0 = handler failed and will be retried on the next OutboxProcessingService tick.';
