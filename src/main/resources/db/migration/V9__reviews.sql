CREATE TABLE reviews (
    id         UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id UUID         NOT NULL UNIQUE REFERENCES bookings(id),
    client_id  UUID         NOT NULL REFERENCES users(id),
    master_id  UUID         NOT NULL REFERENCES master_profiles(id),
    rating     SMALLINT     NOT NULL CHECK (rating BETWEEN 1 AND 5),
    text       TEXT,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_reviews_master_id ON reviews(master_id);
CREATE INDEX idx_reviews_client_id ON reviews(client_id);
