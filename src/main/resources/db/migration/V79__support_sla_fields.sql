ALTER TABLE support_tickets ADD COLUMN first_reply_at TIMESTAMPTZ;
ALTER TABLE support_tickets ADD COLUMN resolved_at TIMESTAMPTZ;
ALTER TABLE support_tickets ADD COLUMN assigned_to UUID REFERENCES users(id);

-- Backfill first_reply_at: first non-internal staff reply where author != ticket author
UPDATE support_tickets st SET first_reply_at = (
    SELECT MIN(tr.created_at) FROM ticket_replies tr
    WHERE tr.ticket_id = st.id
      AND tr.author_id != st.author_id
      AND tr.is_internal = false
) WHERE first_reply_at IS NULL;

-- Backfill resolved_at for RESOLVED/CLOSED tickets (approximate: uses updated_at)
UPDATE support_tickets SET resolved_at = updated_at
WHERE status IN ('RESOLVED', 'CLOSED') AND resolved_at IS NULL;

CREATE INDEX idx_support_tickets_first_reply_at ON support_tickets(first_reply_at);
CREATE INDEX idx_support_tickets_resolved_at ON support_tickets(resolved_at);
CREATE INDEX idx_support_tickets_assigned_to ON support_tickets(assigned_to);
