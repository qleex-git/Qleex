-- T4-6: Service packages / session bundles

CREATE TABLE service_packages (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id        UUID NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    service_id       UUID NOT NULL REFERENCES master_services(id),
    name             TEXT NOT NULL CHECK (char_length(name) BETWEEN 1 AND 100),
    description      TEXT CHECK (description IS NULL OR char_length(description) <= 500),
    sessions_total   INT NOT NULL CHECK (sessions_total BETWEEN 2 AND 50),
    price_kopecks    INT NOT NULL CHECK (price_kopecks > 0),
    valid_days       INT NOT NULL CHECK (valid_days BETWEEN 7 AND 365),
    is_active        BOOLEAN NOT NULL DEFAULT true,
    sort_order       INT NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_service_packages_master ON service_packages (master_id) WHERE is_active;

CREATE TABLE client_packages (
    id                 UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    client_id          UUID NOT NULL REFERENCES users(id),
    package_id         UUID NOT NULL REFERENCES service_packages(id),
    master_id          UUID NOT NULL REFERENCES master_profiles(id),
    service_id         UUID NOT NULL REFERENCES master_services(id),
    sessions_total     INT NOT NULL,
    sessions_remaining INT NOT NULL CHECK (sessions_remaining >= 0),
    price_kopecks      INT NOT NULL,
    status             TEXT NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE','COMPLETED','EXPIRED','CANCELLED')),
    payment_id         UUID REFERENCES payments(id),
    purchased_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at         TIMESTAMPTZ NOT NULL,
    completed_at       TIMESTAMPTZ,
    CONSTRAINT chk_sessions CHECK (sessions_remaining <= sessions_total)
);
CREATE INDEX idx_client_packages_client ON client_packages (client_id, status);
CREATE INDEX idx_client_packages_master ON client_packages (master_id, client_id);

ALTER TABLE bookings ADD COLUMN client_package_id UUID REFERENCES client_packages(id);
