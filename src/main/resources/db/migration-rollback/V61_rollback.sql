-- Rollback for V61__drop_reminder_1h.sql.
-- Restores the bookings.reminder_1h_sent_at column + its idx_bookings_reminder_1h
-- partial index. Re-introducing the column does NOT replay missed 1h reminders;
-- existing rows get NULL (which the scheduler treats as "not yet sent" and
-- would attempt to send 1h reminders for all not-yet-started bookings).
--
-- If the rollback is being applied to recover from an over-aggressive Phase
-- 4 retire, the operator MUST also revert the @Deprecated → @Active enum
-- value flip on REMINDER_1H in DomainEventType + NotificationType AND
-- restore the ReminderScheduler 1h cron + ReminderPublisher.publishReminder1h
-- call site. Schema rollback alone is insufficient.

ALTER TABLE bookings ADD COLUMN IF NOT EXISTS reminder_1h_sent_at timestamp with time zone;

CREATE INDEX IF NOT EXISTS idx_bookings_reminder_1h
    ON bookings (starts_at)
    WHERE reminder_1h_sent_at IS NULL
      AND status IN ('PENDING', 'CONFIRMED');
