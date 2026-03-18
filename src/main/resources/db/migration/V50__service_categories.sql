ALTER TABLE master_services
    ADD COLUMN category TEXT
        CHECK (category IN ('HAIR','NAILS','MAKEUP','BROWS_LASHES','MASSAGE','SKINCARE','HAIR_REMOVAL','OTHER'));

CREATE INDEX idx_master_services_category_active ON master_services (category, master_id)
    WHERE is_active = true AND category IS NOT NULL;
