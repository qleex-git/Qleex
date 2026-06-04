-- Phase 3b — time-bound staff roles.
--
-- role_expires_at: optional expiry for a staff grant. When set and in the past,
-- StaffAccessExpiryScheduler downgrades the user to CLIENT, revokes sessions, audits
-- and notifies. SUPER_ADMIN must never carry an expiry (enforced in the service) and
-- the last active SUPER_ADMIN is never downgraded (countActiveByRole guard).
--
-- role_expiry_warned_at: idempotency marker so the "your access expires soon" warning
-- email is sent once per expiry window (cleared when a new expiry is set).
--
-- Additive + nullable → existing rows unaffected (no expiry = permanent, today's behaviour).

ALTER TABLE users ADD COLUMN role_expires_at TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN role_expiry_warned_at TIMESTAMPTZ;

-- The expiry sweep scans staff rows whose expiry has passed / is approaching.
CREATE INDEX idx_users_role_expires_at ON users (role_expires_at) WHERE role_expires_at IS NOT NULL;
