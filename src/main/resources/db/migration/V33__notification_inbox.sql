CREATE TABLE inbox_notifications (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type            TEXT         NOT NULL CHECK (type IN (
        'BOOKING_CREATED', 'BOOKING_CONFIRMED', 'BOOKING_CANCELLED',
        'BOOKING_COMPLETED', 'BOOKING_NO_SHOW', 'AUTO_NO_SHOW',
        'REMINDER_24H', 'REMINDER_1H',
        'REVIEW_CREATED',
        'TICKET_REPLY_ADDED', 'TICKET_RESOLVED', 'TICKET_REOPENED'
    )),
    title           TEXT         NOT NULL,
    body            TEXT         NOT NULL,
    entity_id       UUID,
    entity_type     TEXT         CHECK (entity_type IN ('BOOKING', 'TICKET')),
    read_at         TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_inbox_user_created ON inbox_notifications(user_id, created_at DESC);
CREATE INDEX idx_inbox_user_unread ON inbox_notifications(user_id) WHERE read_at IS NULL;
-- Dedup: prevent duplicate notifications from retried outbox events
CREATE UNIQUE INDEX idx_inbox_dedup ON inbox_notifications(user_id, type, entity_id)
    WHERE entity_id IS NOT NULL;
