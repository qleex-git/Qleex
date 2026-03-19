CREATE TABLE booking_services (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id          UUID NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
    service_id          UUID REFERENCES master_services(id) ON DELETE SET NULL,
    service_name        TEXT NOT NULL,
    price_kopecks       INT  NOT NULL CHECK (price_kopecks >= 0),
    duration_minutes    INT  NOT NULL CHECK (duration_minutes > 0),
    sort_order          INT  NOT NULL DEFAULT 0 CHECK (sort_order >= 0),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (booking_id, sort_order)
);

CREATE INDEX idx_booking_services_booking ON booking_services(booking_id);

-- Backfill: derive duration from booking time delta, price from snapshot, name from live service
INSERT INTO booking_services (booking_id, service_id, service_name, price_kopecks, duration_minutes, sort_order)
SELECT
    b.id,
    b.service_id,
    ms.name,
    b.service_price_snapshot_kopecks,
    EXTRACT(EPOCH FROM (b.ends_at - b.starts_at))::int / 60,
    0
FROM bookings b
JOIN master_services ms ON ms.id = b.service_id;
