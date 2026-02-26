CREATE TABLE payments (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id      UUID NOT NULL REFERENCES bookings(id),
    amount_kopecks  INTEGER NOT NULL,
    status          TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'AUTHORIZED', 'CAPTURED', 'REFUNDED', 'FAILED')),
    provider        TEXT NOT NULL DEFAULT 'STUB'
        CHECK (provider IN ('STUB', 'YOOKASSA', 'STRIPE')),
    external_id     TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_payments_booking_id ON payments(booking_id);

CREATE TABLE master_payout_settings (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id         UUID NOT NULL UNIQUE REFERENCES master_profiles(id),
    method            TEXT NOT NULL DEFAULT 'CARD'
        CHECK (method IN ('CARD', 'BANK_ACCOUNT', 'SBP')),
    details_encrypted TEXT,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);
