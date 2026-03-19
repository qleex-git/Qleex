CREATE TABLE recurring_bookings (
    id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    client_id             UUID NOT NULL REFERENCES users(id),
    master_id             UUID NOT NULL REFERENCES master_profiles(id),
    service_id            UUID NOT NULL REFERENCES master_services(id),
    interval_weeks        INT NOT NULL CHECK (interval_weeks BETWEEN 1 AND 4),
    day_of_week           TEXT NOT NULL CHECK (day_of_week IN ('MONDAY','TUESDAY','WEDNESDAY','THURSDAY','FRIDAY','SATURDAY','SUNDAY')),
    preferred_time        TIME NOT NULL,
    master_timezone       TEXT NOT NULL,
    status                TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','CANCELLED')),
    ends_on               DATE,
    next_occurrence_date  DATE NOT NULL,
    last_generated_date   DATE,
    consecutive_skips     INT NOT NULL DEFAULT 0,
    cancellation_reason   TEXT CHECK (cancellation_reason IN (
        'CLIENT_REQUEST','MASTER_REQUEST','MASTER_INACTIVE','SERVICE_INACTIVE',
        'NO_SHOW_POLICY','NATURAL_EXPIRY','UNGENERATABLE'
    )),
    cancelled_by          TEXT CHECK (cancelled_by IN ('CLIENT','MASTER','SYSTEM')),
    cancelled_at          TIMESTAMPTZ,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_recurring_bookings_client ON recurring_bookings(client_id);
CREATE INDEX idx_recurring_bookings_master ON recurring_bookings(master_id);
CREATE INDEX idx_recurring_bookings_active ON recurring_bookings(status, next_occurrence_date)
    WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX idx_recurring_bookings_unique_active
    ON recurring_bookings(client_id, master_id, service_id, day_of_week, preferred_time)
    WHERE status = 'ACTIVE';

ALTER TABLE bookings ADD COLUMN recurring_booking_id UUID REFERENCES recurring_bookings(id);
CREATE INDEX idx_bookings_recurring ON bookings(recurring_booking_id)
    WHERE recurring_booking_id IS NOT NULL;
CREATE UNIQUE INDEX idx_bookings_recurring_occurrence
    ON bookings(recurring_booking_id, starts_at)
    WHERE recurring_booking_id IS NOT NULL;
