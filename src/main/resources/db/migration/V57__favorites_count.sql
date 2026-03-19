ALTER TABLE master_profiles ADD COLUMN favorites_count INT NOT NULL DEFAULT 0;

-- Backfill from current data
UPDATE master_profiles mp
SET favorites_count = (
    SELECT COUNT(*) FROM favorites f WHERE f.master_id = mp.id
);

CREATE INDEX idx_master_profiles_favorites_count ON master_profiles(favorites_count DESC);
