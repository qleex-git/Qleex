-- Drop the 1h-before booking reminder (product decision 2026-05-22).
-- Memory note: drop-reminder-1h-backend.md.
--
-- The 24h reminder is sufficient for beauty bookings; the 1h cadence was
-- found to be over-noisy without adding actionable value (24h gives the
-- client time to reschedule, 1h is too late to act on anyway).
--
-- Idempotent — IF EXISTS guards on both the index (V13) and the column (V1).
-- Audit-chain caveat: the REMINDER_1H DomainEventType / NotificationType enum
-- values stay as @Deprecated in Kotlin (audit_events rows with that action
-- already exist in the V25 hash chain; deleting the enum value would break
-- replay).
--
-- Rollback: db/migration-rollback/V61_rollback.sql

DROP INDEX IF EXISTS idx_bookings_reminder_1h;

ALTER TABLE bookings DROP COLUMN IF EXISTS reminder_1h_sent_at;
