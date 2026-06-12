-- V17 — schema hardening follow-ups from the Phase 6 DB audit (2026-06).

-- H1: support_tickets.last_reply_by_role is mapped to the Role enum (@Enumerated STRING) but was
-- the only enum-as-TEXT column on the table without a CHECK. Nullable — the NULL branch is explicit.
ALTER TABLE support_tickets
    ADD CONSTRAINT support_tickets_last_reply_by_role_check
    CHECK (last_reply_by_role IS NULL
        OR last_reply_by_role = ANY (ARRAY['CLIENT', 'MASTER', 'SUPPORT', 'FINANCE', 'ADMIN', 'SUPER_ADMIN']));

-- M2: the admin "list all reports" query (findAllByOrderByCreatedAtDesc) has no status predicate,
-- so idx_abuse_reports_status (status, created_at DESC) cannot serve its ORDER BY — it would
-- seq-scan + sort. Add a created_at index before production load.
CREATE INDEX idx_abuse_reports_created_at ON abuse_reports (created_at DESC);
