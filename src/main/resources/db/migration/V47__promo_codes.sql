CREATE TABLE promo_codes (
    id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    code                 TEXT NOT NULL,
    type                 TEXT NOT NULL
        CHECK (type IN ('REFERRAL_FRIEND','REFERRAL_REWARD','PARTNER_PROMO','MARKETING')),
    discount_type        TEXT NOT NULL CHECK (discount_type IN ('PERCENT','FIXED')),
    discount_value       INT NOT NULL,
    discount_cap_kopecks INT,
    min_order_kopecks    INT NOT NULL DEFAULT 100000,
    max_uses_total       INT,
    max_uses_per_user    INT NOT NULL DEFAULT 1,
    status               TEXT NOT NULL DEFAULT 'ACTIVE'
        CHECK (status IN ('ACTIVE','DISABLED','EXPIRED')),
    owner_user_id        UUID REFERENCES users(id),
    valid_from           TIMESTAMPTZ NOT NULL DEFAULT now(),
    valid_until          TIMESTAMPTZ,
    description          TEXT,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT uq_promo_code UNIQUE (code),
    CONSTRAINT chk_promo_code_format CHECK (code ~ '^[A-Z0-9_-]{3,32}$'),
    CONSTRAINT chk_discount_value_positive CHECK (discount_value > 0),
    CONSTRAINT chk_percent_range CHECK (discount_type != 'PERCENT' OR discount_value BETWEEN 1 AND 100),
    CONSTRAINT chk_min_order_nonneg CHECK (min_order_kopecks >= 0),
    CONSTRAINT chk_max_uses_positive CHECK (max_uses_total IS NULL OR max_uses_total > 0),
    CONSTRAINT chk_max_per_user_positive CHECK (max_uses_per_user > 0),
    CONSTRAINT chk_valid_window CHECK (valid_until IS NULL OR valid_until > valid_from)
);

CREATE INDEX idx_promo_codes_owner ON promo_codes(owner_user_id) WHERE owner_user_id IS NOT NULL;
CREATE INDEX idx_promo_codes_active ON promo_codes(status) WHERE status = 'ACTIVE';

CREATE TABLE promo_usages (
    id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    promo_code_id        UUID NOT NULL REFERENCES promo_codes(id),
    user_id              UUID NOT NULL REFERENCES users(id),
    booking_id           UUID NOT NULL REFERENCES bookings(id),
    discount_kopecks     INT NOT NULL CHECK (discount_kopecks > 0),
    status               TEXT NOT NULL DEFAULT 'APPLIED'
        CHECK (status IN ('APPLIED','RETURNED','CONSUMED')),
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT uq_promo_usage_booking UNIQUE (booking_id)
);

CREATE INDEX idx_promo_usages_code ON promo_usages(promo_code_id);
CREATE INDEX idx_promo_usages_user ON promo_usages(user_id);
CREATE INDEX idx_promo_usages_active ON promo_usages(promo_code_id, status)
    WHERE status IN ('APPLIED','CONSUMED');

ALTER TABLE bookings ADD COLUMN promo_code_id UUID REFERENCES promo_codes(id);
ALTER TABLE bookings ADD COLUMN discount_amount_kopecks INT NOT NULL DEFAULT 0;
