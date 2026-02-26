CREATE TABLE salons (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name          TEXT NOT NULL,
    owner_id      UUID NOT NULL REFERENCES users(id),
    logo_url      TEXT,
    primary_color TEXT DEFAULT '#000000',
    settings      JSONB DEFAULT '{}',
    is_active     BOOLEAN NOT NULL DEFAULT true,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_salons_owner ON salons(owner_id);

ALTER TABLE master_profiles ADD COLUMN salon_id UUID REFERENCES salons(id);
