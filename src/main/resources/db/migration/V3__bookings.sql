CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE bookings
(
    id                   UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    client_id            UUID        NOT NULL REFERENCES users (id) ON DELETE RESTRICT,
    master_id            UUID        NOT NULL REFERENCES master_profiles (id) ON DELETE RESTRICT,
    service_id           UUID        NOT NULL REFERENCES master_services (id) ON DELETE RESTRICT,
    starts_at            TIMESTAMPTZ NOT NULL,
    ends_at              TIMESTAMPTZ NOT NULL,
    status               TEXT        NOT NULL DEFAULT 'PENDING' CHECK (status IN (
        'PENDING', 'CONFIRMED', 'CANCELLED', 'COMPLETED', 'NO_SHOW'
        )),
    cancelled_by         TEXT CHECK (cancelled_by IN ('CLIENT', 'MASTER', 'SYSTEM')),
    cancel_reason        TEXT,
    reminder_24h_sent_at TIMESTAMPTZ,
    reminder_1h_sent_at  TIMESTAMPTZ,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_booking_times CHECK (ends_at > starts_at)
);

ALTER TABLE bookings
    ADD CONSTRAINT no_master_double_booking
        EXCLUDE USING GIST (
        master_id WITH =,
        tstzrange(starts_at, ends_at, '[)') WITH &&
        ) WHERE (status NOT IN ('CANCELLED'));

CREATE INDEX idx_bookings_client_id ON bookings (client_id);
CREATE INDEX idx_bookings_master_id ON bookings (master_id);
CREATE INDEX idx_bookings_starts_at ON bookings (starts_at);
CREATE INDEX idx_bookings_status    ON bookings (status);
