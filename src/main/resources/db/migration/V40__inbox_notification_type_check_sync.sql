-- V40 — fix squash-drift on inbox_notifications.type CHECK (2026-06-21).
--
-- The V1 baseline CHECK (snapshot of the pre-squash schema) drifted from the current
-- NotificationType enum: four values that LIVE handlers write are NOT in the CHECK, so on a
-- fresh DB (CI, or a future prod re-bootstrap) the first such insert throws a
-- DataIntegrityViolationException:
--   • CHAT_MESSAGE      — ChatNotificationHandler.handleInbox (every chat message)
--   • WAITLIST_AVAILABLE— WaitlistNotificationHandler
--   • REBOOK_REMINDER   — RebookNotificationHandler
--   • REVIEW_REQUEST    — post-visit review prompt (C1)
-- (Unit tests didn't catch it — the chat/waitlist/rebook notification handler tests mock
-- inboxService, so the CHECK is never exercised.)
--
-- ADDITIVE on purpose: the new ARRAY is a strict SUPERSET of the old one (the seven now-stale
-- values from pre-squash history are KEPT, not dropped), so ADD CONSTRAINT cannot fail validating
-- any pre-existing row on any DB. Same pattern as V6 (TELEGRAM channel) and V9 (REVIEW_REQUESTS
-- opt-out). Pruning the stale values is left out deliberately — it would risk failing on a prod row.

ALTER TABLE inbox_notifications DROP CONSTRAINT inbox_notifications_type_check;
ALTER TABLE inbox_notifications
    ADD CONSTRAINT inbox_notifications_type_check
    CHECK (type = ANY (ARRAY[
        -- existing baseline values (kept verbatim)
        'BOOKING_CREATED', 'BOOKING_CONFIRMED', 'BOOKING_CANCELLED', 'BOOKING_COMPLETED',
        'BOOKING_NO_SHOW', 'BOOKING_REMINDER_24H', 'BOOKING_REMINDER_1H', 'BOOKING_RESCHEDULED',
        'REVIEW_RECEIVED', 'REVIEW_REPLY', 'TIP_RECEIVED', 'TICKET_STATUS_CHANGED', 'TICKET_REPLY',
        'SYSTEM', 'BOOKING_CLIENT_ARRIVED', 'AUTO_COMPLETED', 'AUTO_NO_SHOW', 'REMINDER_24H',
        'REMINDER_1H', 'REVIEW_CREATED', 'TICKET_REPLY_ADDED', 'TICKET_RESOLVED', 'TICKET_REOPENED',
        -- V40: the four live enum values that were missing
        'CHAT_MESSAGE', 'WAITLIST_AVAILABLE', 'REBOOK_REMINDER', 'REVIEW_REQUEST'
    ]));
