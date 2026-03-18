ALTER TABLE bookings ADD COLUMN reschedule_count INT NOT NULL DEFAULT 0;
ALTER TABLE bookings ADD CONSTRAINT bookings_reschedule_count_non_negative
    CHECK (reschedule_count >= 0);
