-- T4-6: Gift cards — stored value prepaid instrument

CREATE TABLE gift_cards (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    code            TEXT NOT NULL UNIQUE,
    purchaser_id    UUID NOT NULL REFERENCES users(id),
    amount_kopecks  INT NOT NULL CHECK (amount_kopecks BETWEEN 100000 AND 5000000),
    balance_kopecks INT NOT NULL CHECK (balance_kopecks >= 0 AND balance_kopecks <= amount_kopecks),
    status          TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING','ACTIVE','PARTIALLY_USED','FULLY_USED','EXPIRED','CANCELLED')),
    recipient_email TEXT,
    recipient_phone TEXT,
    recipient_name  TEXT CHECK (recipient_name IS NULL OR char_length(recipient_name) <= 100),
    message         TEXT CHECK (message IS NULL OR char_length(message) <= 500),
    master_id       UUID REFERENCES master_profiles(id),
    payment_id      UUID REFERENCES payments(id),
    purchased_at    TIMESTAMPTZ,
    activated_at    TIMESTAMPTZ,
    expires_at      TIMESTAMPTZ NOT NULL,
    redeemed_by     UUID REFERENCES users(id),
    redeemed_at     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_gift_cards_code ON gift_cards (code);
CREATE INDEX idx_gift_cards_purchaser ON gift_cards (purchaser_id, created_at DESC);

CREATE TABLE gift_card_usages (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    gift_card_id   UUID NOT NULL REFERENCES gift_cards(id),
    booking_id     UUID NOT NULL REFERENCES bookings(id),
    amount_kopecks INT NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_gift_card_usage_booking UNIQUE (gift_card_id, booking_id)
);
CREATE INDEX idx_gift_card_usages_card ON gift_card_usages (gift_card_id);

ALTER TABLE bookings ADD COLUMN gift_card_id UUID REFERENCES gift_cards(id);
ALTER TABLE bookings ADD COLUMN gift_card_amount_kopecks INT DEFAULT 0;
