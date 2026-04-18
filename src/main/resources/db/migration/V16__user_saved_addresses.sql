-- V16: per-client saved addresses (Home / Work / Other).
--
-- Part of Phase 3 of the Location OS rollout (docs/location-surface-audit.md).
-- Data lives exclusively in the owner's session: no join ever exposes these
-- rows to masters or to public endpoints. The privacy matrix enforces this
-- at the projection layer — no API endpoint may return saved_addresses of
-- a user other than the authenticated caller.

CREATE TABLE user_saved_addresses (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    label VARCHAR(16) NOT NULL CHECK (label IN ('HOME', 'WORK', 'OTHER')),
    title TEXT,
    address TEXT NOT NULL,
    short_address TEXT,
    latitude DOUBLE PRECISION NOT NULL,
    longitude DOUBLE PRECISION NOT NULL,
    precision_level VARCHAR(16) NOT NULL DEFAULT 'EXACT'
        CHECK (precision_level IN ('EXACT', 'GENERALIZED', 'AREA', 'NONE')),
    geo_source VARCHAR(16),
    access_notes JSONB,
    created_at TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMP NOT NULL DEFAULT NOW(),

    CONSTRAINT user_saved_addresses_coords_paired
        CHECK ((latitude IS NOT NULL) = (longitude IS NOT NULL))
);

-- One HOME and one WORK per user (OTHER can repeat — e.g. "Дача", "Офис#2").
CREATE UNIQUE INDEX idx_user_saved_addresses_home
    ON user_saved_addresses (user_id)
    WHERE label = 'HOME';

CREATE UNIQUE INDEX idx_user_saved_addresses_work
    ON user_saved_addresses (user_id)
    WHERE label = 'WORK';

CREATE INDEX idx_user_saved_addresses_user_id ON user_saved_addresses (user_id);
