-- V39 — pair-chat complaint target (2026-06). Batch-2 Increment-4 follow-up.
--
-- A complaint about a relationship (pair-chat) message has no booking, so support_tickets.booking_id
-- can't carry it. Add a nullable thread_id FK so:
--   1) a client can report a bookingless message → a SAFETY SupportTicket linked to the thread, and
--   2) chat retention can protect a reported bookingless message until the ticket closes (the retention
--      purge already excludes threads whose BOOKING has an open ticket; this extends that protection to
--      threads referenced directly by an open ticket's thread_id).
--
-- ON DELETE SET NULL: erasing a thread (152-ФЗ) must not block on a historical ticket; the ticket row
-- survives with thread_id nulled (its message snapshot text is self-contained for audit).

ALTER TABLE support_tickets
    ADD COLUMN thread_id UUID REFERENCES booking_chat_threads (id) ON DELETE SET NULL;

-- FK index (project convention: every FK is indexed). Partial — only complaint tickets set it.
CREATE INDEX ix_support_tickets_thread_id ON support_tickets (thread_id) WHERE thread_id IS NOT NULL;

-- Enforce at the DB layer what the application asserts: a COMPLAINT must target SOMETHING (a booking
-- OR a pair-chat thread). Without this, a bug/raw insert could leave a complaint with neither FK set —
-- an invalid row that would also evade both retention-exclusion subqueries. No existing rows violate it
-- (pre-V39 complaints always set booking_id; non-complaints are unconstrained).
ALTER TABLE support_tickets
    ADD CONSTRAINT chk_support_tickets_complaint_target
    CHECK (type <> 'COMPLAINT' OR booking_id IS NOT NULL OR thread_id IS NOT NULL);
