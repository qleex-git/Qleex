CREATE TABLE waitlist_entries (
    id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    client_id            UUID NOT NULL REFERENCES users(id),
    master_id            UUID NOT NULL REFERENCES master_profiles(id),
    service_id           UUID NOT NULL REFERENCES master_services(id),
    desired_date         DATE NOT NULL,
    desired_time_from    TIME,
    desired_time_to      TIME,
    status               TEXT NOT NULL DEFAULT 'ACTIVE'
                         CHECK (status IN ('ACTIVE', 'OFFERED', 'BOOKED', 'EXPIRED', 'CANCELLED')),
    offered_at           TIMESTAMPTZ,
    offer_expires_at     TIMESTAMPTZ,
    booked_at            TIMESTAMPTZ,
    cancelled_at         TIMESTAMPTZ,
    converted_booking_id UUID REFERENCES bookings(id),
    expires_at           TIMESTAMPTZ NOT NULL,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_waitlist_client_master_service_date
        UNIQUE (client_id, master_id, service_id, desired_date)
);

CREATE INDEX idx_waitlist_master_date_active
    ON waitlist_entries (master_id, desired_date) WHERE status = 'ACTIVE';

CREATE INDEX idx_waitlist_master_date_offered
    ON waitlist_entries (master_id, desired_date) WHERE status = 'OFFERED';

CREATE INDEX idx_waitlist_client_active
    ON waitlist_entries (client_id) WHERE status IN ('ACTIVE', 'OFFERED');

CREATE INDEX idx_waitlist_expires
    ON waitlist_entries (expires_at) WHERE status = 'ACTIVE';

CREATE INDEX idx_waitlist_offer_expires
    ON waitlist_entries (offer_expires_at) WHERE status = 'OFFERED';
