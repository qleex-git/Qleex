ALTER TABLE master_profiles
    ADD COLUMN cancellation_window_hours INTEGER NOT NULL DEFAULT 24;

ALTER TABLE bookings
    ADD COLUMN is_late_cancellation BOOLEAN NOT NULL DEFAULT FALSE;
