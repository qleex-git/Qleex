-- Optimistic locking for waitlist entries (B2.5 concurrency hardening).
-- Prevents concurrent status overwrites when multiple evaluation scopes touch the same entry.
ALTER TABLE waitlist_entries ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
