-- Partial indexes for scheduler sentinel columns.
-- Without these, scheduler queries degrade to full table scans on every tick.

-- ReminderScheduler: 24h reminders (runs every 5 min)
CREATE INDEX idx_bookings_reminder_24h
    ON bookings (starts_at)
    WHERE reminder_24h_sent_at IS NULL
      AND status IN ('PENDING', 'CONFIRMED');

-- ReminderScheduler: 1h reminders (runs every 1 min)
CREATE INDEX idx_bookings_reminder_1h
    ON bookings (starts_at)
    WHERE reminder_1h_sent_at IS NULL
      AND status IN ('PENDING', 'CONFIRMED');

-- AutoBookingLifecycleScheduler: arrival reminders
CREATE INDEX idx_bookings_arrival_reminder
    ON bookings (starts_at)
    WHERE arrived_reminder_sent_at IS NULL
      AND status = 'CONFIRMED';

-- AutoBookingLifecycleScheduler: complete reminders
CREATE INDEX idx_bookings_complete_reminder
    ON bookings (ends_at)
    WHERE complete_reminder_sent_at IS NULL
      AND status = 'CLIENT_ARRIVED';

-- Aftercare scheduler
CREATE INDEX idx_bookings_aftercare
    ON bookings (completed_at)
    WHERE aftercare_sent_at IS NULL
      AND completed_at IS NOT NULL;
