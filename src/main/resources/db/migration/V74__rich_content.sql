-- T4-7: Rich Content — intake forms, shoppable portfolio, review photos

-- 1. Intake forms
CREATE TABLE intake_forms (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id  UUID NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    service_id UUID NOT NULL REFERENCES master_services(id) ON DELETE CASCADE,
    name       TEXT NOT NULL CHECK (char_length(name) BETWEEN 1 AND 100),
    questions  JSONB NOT NULL,
    is_active  BOOLEAN NOT NULL DEFAULT true,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_intake_form_service UNIQUE (service_id)
);
CREATE INDEX idx_intake_forms_master ON intake_forms (master_id) WHERE is_active;

CREATE TABLE intake_responses (
    id                 UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    booking_id         UUID NOT NULL REFERENCES bookings(id) ON DELETE CASCADE UNIQUE,
    form_id            UUID NOT NULL REFERENCES intake_forms(id),
    questions_snapshot JSONB NOT NULL,
    answers            JSONB NOT NULL,
    submitted_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 2. Portfolio service link
ALTER TABLE master_portfolio_photos ADD COLUMN service_id UUID REFERENCES master_services(id);

-- 3. Review photos
CREATE TABLE review_photos (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    review_id   UUID NOT NULL REFERENCES reviews(id) ON DELETE CASCADE,
    photo_url   TEXT NOT NULL,
    storage_key TEXT NOT NULL,
    sort_order  INT NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_review_photos_review ON review_photos (review_id);
