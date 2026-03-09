-- Extend payments role CHECK to include TIP
-- V19 added role with inline CHECK (auto-named); V21 doesn't rename it
ALTER TABLE payments DROP CONSTRAINT IF EXISTS payments_role_check;
ALTER TABLE payments DROP CONSTRAINT IF EXISTS payments_check;
ALTER TABLE payments ADD CONSTRAINT payments_role_check CHECK (role IN ('DEPOSIT', 'REMAINING', 'TIP'));

-- Extend inbox notification type CHECK to include TIP_RECEIVED
ALTER TABLE inbox_notifications DROP CONSTRAINT inbox_notifications_type_check;
ALTER TABLE inbox_notifications ADD CONSTRAINT inbox_notifications_type_check CHECK (type IN (
    'BOOKING_CREATED', 'BOOKING_CONFIRMED', 'BOOKING_CANCELLED',
    'BOOKING_COMPLETED', 'BOOKING_NO_SHOW', 'AUTO_NO_SHOW',
    'REMINDER_24H', 'REMINDER_1H',
    'REVIEW_CREATED', 'REVIEW_REPLY',
    'TICKET_REPLY_ADDED', 'TICKET_RESOLVED', 'TICKET_REOPENED',
    'TIP_RECEIVED'
));

-- Extend inbox notification entity_type CHECK to include PAYMENT
ALTER TABLE inbox_notifications DROP CONSTRAINT inbox_notifications_entity_type_check;
ALTER TABLE inbox_notifications ADD CONSTRAINT inbox_notifications_entity_type_check CHECK (entity_type IN ('BOOKING', 'TICKET', 'REVIEW', 'PAYMENT'));
