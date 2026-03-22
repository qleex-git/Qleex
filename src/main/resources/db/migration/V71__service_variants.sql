-- T4-5: Service variants (price tiers) + booking variant snapshots

CREATE TABLE service_variants (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    service_id       UUID NOT NULL REFERENCES master_services(id) ON DELETE CASCADE,
    name             TEXT NOT NULL CHECK (char_length(name) BETWEEN 1 AND 100),
    price_kopecks    INT NOT NULL CHECK (price_kopecks > 0),
    duration_minutes INT NOT NULL CHECK (duration_minutes > 0 AND duration_minutes <= 480),
    sort_order       INT NOT NULL DEFAULT 0,
    is_active        BOOLEAN NOT NULL DEFAULT true,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_service_variant_active_name
    ON service_variants (service_id, lower(name)) WHERE is_active = true;
CREATE INDEX idx_service_variants_service ON service_variants (service_id) WHERE is_active;

ALTER TABLE bookings ADD COLUMN variant_id UUID REFERENCES service_variants(id);
ALTER TABLE bookings ADD COLUMN variant_name_snapshot TEXT;

ALTER TABLE booking_services ADD COLUMN variant_id UUID;
ALTER TABLE booking_services ADD COLUMN variant_name TEXT;
