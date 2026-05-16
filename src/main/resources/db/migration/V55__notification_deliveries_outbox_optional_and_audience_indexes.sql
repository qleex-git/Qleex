-- PR-§11.5 final-audit follow-up — two unrelated correctness items
-- bundled into one migration to keep the change-set small.
--
-- 1. `notification_deliveries.outbox_event_id` MUST become nullable.
--    The campaign worker (EmailCampaignBatchProcessor.sendOne) creates
--    delivery rows for campaign sends WITHOUT going through the outbox
--    table — campaigns have their own worklist in email_campaign_sends.
--    The pre-V55 schema required `outbox_event_id NOT NULL` with a FK
--    to outbox_events(id) — so the worker's `outboxEventId =
--    UUID.randomUUID()` would FK-violate on every campaign send. This
--    was missed by unit-test coverage because the tests mocked away
--    the JPA save. The integration-test pass at V55+ exercises the
--    real persist path.
--
--    Relaxation: the FK to outbox_events stays (rows with a non-null
--    outbox_event_id still reference a valid outbox row). What changes
--    is the NOT NULL — campaign-originated delivery rows leave the
--    column NULL and use `campaign_id` (V53) as the source link.
--
-- 2. Add the two indexes the §11.5 plan called for in B2's EXPLAIN
--    ANALYZE pre-check:
--    - `users(role)` — partial WHERE status='ACTIVE' for the audience
--      query's role filter. Without it, role-filter execution falls
--      back to a parallel seq scan as the user count grows.
--    - `bookings(client_id, created_at DESC)` — supports the audience
--      filter's `lastBookingAfter` predicate (`EXISTS booking WHERE
--      client_id = u.id AND starts_at > X`) by avoiding a full
--      bookings scan per user.

-- 1. Make notification_deliveries.outbox_event_id nullable.
ALTER TABLE notification_deliveries
    ALTER COLUMN outbox_event_id DROP NOT NULL;

-- Document the invariant via CHECK: either outbox_event_id OR
-- campaign_id must be present — a delivery row with neither has no
-- traceable source and is data corruption.
ALTER TABLE notification_deliveries
    ADD CONSTRAINT notification_deliveries_source_link_check
    CHECK (outbox_event_id IS NOT NULL OR campaign_id IS NOT NULL);

-- 2. B2 audience-query indexes the plan called for.
-- users(role) — partial on ACTIVE because that's the only role-relevant
-- subset for marketing. Reduces index size; matches the audience query
-- predicate exactly.
CREATE INDEX IF NOT EXISTS idx_users_role_active_partial
    ON users (role)
    WHERE status = 'ACTIVE' AND deletion_finalized_at IS NULL;

-- bookings(client_id, starts_at DESC) — supports `lastBookingAfter`
-- audience filter. Existing idx_bookings_client_id is single-column;
-- the new index is composite for the EXISTS-with-range pattern.
CREATE INDEX IF NOT EXISTS idx_bookings_client_starts_at
    ON bookings (client_id, starts_at DESC);
