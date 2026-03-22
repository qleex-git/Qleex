-- T5-2: Abandoned booking recovery — booking intent tracking

CREATE TABLE booking_intents (
    id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    client_id            UUID NOT NULL REFERENCES users(id),
    master_id            UUID NOT NULL REFERENCES master_profiles(id),
    service_id           UUID NOT NULL REFERENCES master_services(id),
    variant_id           UUID REFERENCES service_variants(id),
    desired_start        TIMESTAMPTZ NOT NULL,
    status               TEXT NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE','NOTIFIED','CONVERTED','EXPIRED','DISMISSED')),
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    notified_at          TIMESTAMPTZ,
    notification_attempts INT NOT NULL DEFAULT 0,
    converted_at         TIMESTAMPTZ,
    converted_booking_id UUID REFERENCES bookings(id),
    dismissed_at         TIMESTAMPTZ
);

CREATE INDEX idx_booking_intents_open ON booking_intents (created_at)
    WHERE status IN ('ACTIVE', 'NOTIFIED');
CREATE INDEX idx_booking_intents_client ON booking_intents (client_id, created_at DESC);
CREATE INDEX idx_booking_intents_conversion ON booking_intents (client_id, master_id, service_id, desired_start)
    WHERE status IN ('ACTIVE', 'NOTIFIED');
