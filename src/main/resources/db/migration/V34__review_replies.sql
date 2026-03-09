ALTER TABLE reviews
    ADD COLUMN master_reply    TEXT,
    ADD COLUMN master_reply_at TIMESTAMPTZ;

ALTER TABLE reviews
    ADD CONSTRAINT chk_review_reply
    CHECK ((master_reply IS NULL) = (master_reply_at IS NULL));

-- Extend inbox_notifications type CHECK to include REVIEW_REPLY
ALTER TABLE inbox_notifications
    DROP CONSTRAINT inbox_notifications_type_check;
ALTER TABLE inbox_notifications
    ADD CONSTRAINT inbox_notifications_type_check CHECK (type IN (
        'BOOKING_CREATED', 'BOOKING_CONFIRMED', 'BOOKING_CANCELLED',
        'BOOKING_COMPLETED', 'BOOKING_NO_SHOW', 'AUTO_NO_SHOW',
        'REMINDER_24H', 'REMINDER_1H',
        'REVIEW_CREATED', 'REVIEW_REPLY',
        'TICKET_REPLY_ADDED', 'TICKET_RESOLVED', 'TICKET_REOPENED'
    ));

-- Extend inbox_notifications entity_type CHECK to include REVIEW
ALTER TABLE inbox_notifications
    DROP CONSTRAINT inbox_notifications_entity_type_check;
ALTER TABLE inbox_notifications
    ADD CONSTRAINT inbox_notifications_entity_type_check CHECK (entity_type IN ('BOOKING', 'TICKET', 'REVIEW'));
