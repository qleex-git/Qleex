-- V70: add outbox_events.claimed_at for the two-phase (claim → process) outbox loop.
--
-- Background (audit finding H1): OutboxProcessingService.processEvents() used to
-- hold ONE @Transactional — including the FOR UPDATE SKIP LOCKED row locks — open
-- across every handler in the batch, and several handlers do blocking network I/O
-- (APNs / FCM / RuStore / HMS push, email/SMS, CalDAV). A degraded provider (~10s
-- per call) could keep a pooled DB connection + up to 100 row locks held for the
-- whole batch, well past the 2-minute scheduler lock lease.
--
-- The fix splits processing into a short CLAIM transaction (select a batch FOR
-- UPDATE SKIP LOCKED, stamp claimed_at, COMMIT — releasing the locks immediately)
-- and a per-event REQUIRES_NEW transaction that runs the handlers. claimed_at is
-- the visibility marker: the claim query skips rows claimed within the visibility
-- window, so a claimed-but-not-yet-processed event is not re-selected by the next
-- tick or another pod. If the pod crashes mid-processing, claimed_at ages past the
-- window and the row becomes claimable again — at-least-once delivery is preserved.
--
-- Purely additive, nullable, no backfill: every existing row is claimable
-- immediately (claimed_at IS NULL). Reversible by dropping the column once no code
-- references it.

ALTER TABLE outbox_events
    ADD COLUMN claimed_at timestamptz;

COMMENT ON COLUMN outbox_events.claimed_at IS
    'Two-phase outbox claim marker (V70). Stamped when a processor claims the row; '
    'the claim query skips rows claimed within app.outbox.claim-visibility-timeout-seconds '
    'so an in-flight event is not double-processed. Cleared implicitly when the row is '
    'processed (processed_at set) or dead-lettered. A stale claimed_at (older than the '
    'visibility window) makes the row claimable again after a crash — preserves at-least-once.';

-- The existing partial index idx_outbox_events_unprocessed_live (created_at)
-- WHERE processed_at IS NULL AND dead_lettered_at IS NULL already serves the claim
-- query's ORDER BY created_at over the live set; the extra
-- "(claimed_at IS NULL OR claimed_at < :staleBefore)" predicate is a cheap residual
-- filter on the same small live partition, so no new index is needed.
