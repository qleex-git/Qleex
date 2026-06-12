-- V13 — CSAT ratings on resolved support tickets (2026-06).
--
-- One rating per ticket (UNIQUE(ticket_id)). Submitted by the ticket author once the ticket
-- is RESOLVED/CLOSED. Additive table; FK-indexes per convention (UNIQUE(ticket_id) already
-- provides the ticket index, so only user_id needs an explicit one).

CREATE TABLE support_ticket_ratings (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    ticket_id   uuid NOT NULL,
    user_id     uuid NOT NULL,
    score       integer NOT NULL,
    comment     text,
    created_at  timestamp with time zone NOT NULL DEFAULT now(),
    CONSTRAINT support_ticket_ratings_ticket_fk FOREIGN KEY (ticket_id) REFERENCES support_tickets(id),
    CONSTRAINT support_ticket_ratings_user_fk FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT support_ticket_ratings_score_check CHECK (score BETWEEN 1 AND 5),
    CONSTRAINT support_ticket_ratings_ticket_unique UNIQUE (ticket_id)
);

CREATE INDEX idx_support_ticket_ratings_user ON support_ticket_ratings (user_id);
