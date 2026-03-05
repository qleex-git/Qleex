ALTER TABLE master_profiles ADD COLUMN slug TEXT;
ALTER TABLE master_profiles ADD COLUMN slug_changed_at TIMESTAMPTZ;
CREATE UNIQUE INDEX idx_master_profiles_slug ON master_profiles(slug) WHERE slug IS NOT NULL;

CREATE TABLE master_slug_history (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id UUID NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    slug TEXT NOT NULL,
    replaced_by TEXT,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX idx_master_slug_history_slug ON master_slug_history(slug);
CREATE INDEX idx_master_slug_history_master_id ON master_slug_history(master_id);
