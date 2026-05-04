-- F74: Outbox dead-letter pattern.
--
-- Persistently failing events (corrupted payload, handler bug, downstream
-- always-down) currently retry forever — the same event is fetched on every
-- scheduler tick because `processed_at` stays null. With no retry counter,
-- ops cannot distinguish "waiting" from "failed N times" and a poison-pill
-- can stall every batch slice it shares with other rows.
--
-- Add retry_count + last_failed_at + dead_lettered_at + last_error so:
--   1. OutboxProcessingService bumps retry_count on every failure;
--   2. After DEAD_LETTER_THRESHOLD attempts the event is marked dead-lettered;
--   3. findUnprocessedForUpdate filters `dead_lettered_at IS NULL` so dead
--      events stop competing for the SKIP LOCKED slot but stay in the table
--      for forensic inspection.

ALTER TABLE outbox_events
    ADD COLUMN IF NOT EXISTS retry_count       INTEGER     NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS last_failed_at    TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS dead_lettered_at  TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS last_error        VARCHAR(512);

-- Index on (processed_at, dead_lettered_at) to keep the unprocessed scan
-- index-backed under both filters. The hot query has both NULL checks plus
-- ORDER BY created_at — a partial index on the live work set is the
-- smallest write-amplification footprint.
CREATE INDEX IF NOT EXISTS idx_outbox_events_unprocessed_live
    ON outbox_events (created_at ASC)
    WHERE processed_at IS NULL
      AND dead_lettered_at IS NULL;

-- Forensic index for ops queries on dead-lettered events.
CREATE INDEX IF NOT EXISTS idx_outbox_events_dead_lettered
    ON outbox_events (dead_lettered_at DESC)
    WHERE dead_lettered_at IS NOT NULL;

COMMENT ON COLUMN outbox_events.retry_count IS
    'Number of failed handler attempts. Reset to 0 only on successful processing.';
COMMENT ON COLUMN outbox_events.dead_lettered_at IS
    'Set when retry_count reaches OutboxEvent.DEAD_LETTER_THRESHOLD. Excluded from findUnprocessedForUpdate.';
