CREATE TABLE support_tickets (
    id                      UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    author_id               UUID         NOT NULL REFERENCES users(id),
    booking_id              UUID         REFERENCES bookings(id),
    type                    TEXT         NOT NULL CHECK (type IN ('COMPLAINT', 'GENERAL')),
    status                  TEXT         NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'IN_PROGRESS', 'RESOLVED', 'CLOSED')),
    category                TEXT         NOT NULL DEFAULT 'OTHER' CHECK (category IN ('PAYMENT', 'NO_SHOW', 'QUALITY', 'LATENESS', 'TECHNICAL', 'SAFETY', 'ACCOUNT', 'OTHER')),
    severity                TEXT         NOT NULL DEFAULT 'STANDARD' CHECK (severity IN ('STANDARD', 'URGENT', 'SAFETY')),
    source                  TEXT         NOT NULL DEFAULT 'DIRECT' CHECK (source IN ('BOOKING_DETAIL', 'PROFILE', 'DIRECT')),
    subject                 TEXT,
    -- Denormalized summary (updated on every reply)
    reply_count             INT          NOT NULL DEFAULT 0,
    last_reply_at           TIMESTAMPTZ,
    last_reply_preview      TEXT,
    last_reply_by_role      TEXT,
    has_unread_staff_reply  BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at              TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at              TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE ticket_replies (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    ticket_id   UUID         NOT NULL REFERENCES support_tickets(id) ON DELETE CASCADE,
    author_id   UUID         NOT NULL REFERENCES users(id),
    message     TEXT         NOT NULL,
    is_internal BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_support_tickets_author ON support_tickets(author_id);
CREATE INDEX idx_support_tickets_status ON support_tickets(status);
CREATE INDEX idx_support_tickets_updated ON support_tickets(updated_at DESC);
CREATE INDEX idx_support_tickets_booking ON support_tickets(booking_id) WHERE booking_id IS NOT NULL;
CREATE INDEX idx_ticket_replies_ticket ON ticket_replies(ticket_id);
