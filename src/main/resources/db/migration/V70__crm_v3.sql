-- T4-4: CRM v3 — visit photos, aftercare, birthday greetings, client export

-- 1. Visit photos with upload status
CREATE TABLE visit_photos (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id  UUID NOT NULL REFERENCES bookings(id) ON DELETE CASCADE,
    master_id   UUID NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    client_id   UUID NOT NULL REFERENCES users(id),
    type        TEXT NOT NULL CHECK (type IN ('BEFORE', 'AFTER')),
    status      TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'READY')),
    photo_url   TEXT,
    storage_key TEXT NOT NULL,
    sort_order  INT NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_visit_photos_booking ON visit_photos (booking_id);
CREATE INDEX idx_visit_photos_client ON visit_photos (master_id, client_id, created_at DESC);

-- 2. Aftercare text on services
ALTER TABLE master_services ADD COLUMN aftercare_text TEXT
    CHECK (aftercare_text IS NULL OR char_length(aftercare_text) <= 1000);

-- 3. Birthday greeting tracking
ALTER TABLE client_notes ADD COLUMN last_birthday_greeting_year INT;

-- 4. Aftercare sent tracking
ALTER TABLE bookings ADD COLUMN aftercare_sent_at TIMESTAMPTZ;
