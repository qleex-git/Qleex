-- I11: Enable pg_trgm for fuzzy search (ILIKE with GIN index)
CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- I11: GIN trigram index on master display_name for ILIKE search
CREATE INDEX idx_master_profiles_display_name_trgm
    ON master_profiles USING GIN (display_name gin_trgm_ops);

-- I11: GIN trigram index on master_services.name for ILIKE search
CREATE INDEX idx_master_services_name_trgm
    ON master_services USING GIN (name gin_trgm_ops);

-- I11: Featured masters flag (admin-managed)
ALTER TABLE master_profiles ADD COLUMN is_featured BOOLEAN NOT NULL DEFAULT FALSE;

-- I11: Partial index for featured masters (sparse, fast lookup)
CREATE INDEX idx_master_profiles_featured
    ON master_profiles (is_featured) WHERE is_featured = TRUE;
