-- V24 — cascade support_ticket_ratings when its parent ticket is deleted (2026-06).
--
-- support_ticket_ratings.ticket_id FK had no ON DELETE action, so a hard-delete or
-- purge of a support_ticket would fail with a FK violation (the rating would orphan-
-- block the delete). A rating has no meaning without its ticket — it should die with
-- it, exactly like ticket_replies (baseline: ticket_replies_ticket_id_fkey ...
-- REFERENCES support_tickets(id) ON DELETE CASCADE).
--
-- Tickets are soft-delete today, so this is defensive hardening for future hard-
-- delete / data-purge (152-ФЗ erasure) paths. No data change; the constraint is
-- re-validated against existing rows (all ticket_ids already reference live tickets).

ALTER TABLE support_ticket_ratings
    DROP CONSTRAINT support_ticket_ratings_ticket_fk;

ALTER TABLE support_ticket_ratings
    ADD CONSTRAINT support_ticket_ratings_ticket_fk
        FOREIGN KEY (ticket_id) REFERENCES support_tickets(id) ON DELETE CASCADE;
