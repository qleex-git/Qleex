-- ============================================================
-- V12: Salon Service Catalog
-- Introduces salon_services (centralized catalog) and refactors
-- salon_master_services into a join table with optional overrides.
-- ============================================================

-- 1. Create salon service catalog table
CREATE TABLE salon_services (
    id UUID DEFAULT gen_random_uuid() PRIMARY KEY,
    salon_id UUID NOT NULL REFERENCES salons(id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    price_kopecks INT NOT NULL,
    duration_minutes INT NOT NULL DEFAULT 60,
    category TEXT CHECK (category IS NULL OR category IN (
        'HAIR', 'NAILS', 'FACE', 'BODY', 'BROWS_LASHES', 'MASSAGE', 'TATTOO', 'COSMETOLOGY', 'OTHER'
    )),
    description TEXT,
    auto_confirm BOOLEAN NOT NULL DEFAULT FALSE,
    aftercare_text TEXT,
    sort_order INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_salon_services_salon ON salon_services(salon_id);

-- 2. Deduplicate existing salon_master_services into salon_services catalog
--    Group by (salon_id, LOWER(TRIM(name))), take first occurrence's price/duration
INSERT INTO salon_services (salon_id, name, price_kopecks, duration_minutes, sort_order, created_at)
SELECT DISTINCT ON (sm.salon_id, LOWER(TRIM(sms.name)))
       sm.salon_id,
       TRIM(sms.name),
       sms.price_kopecks,
       sms.duration_minutes,
       sms.sort_order,
       sms.created_at
FROM salon_master_services sms
JOIN salon_masters sm ON sm.id = sms.salon_master_id
WHERE sms.is_active = TRUE
ORDER BY sm.salon_id, LOWER(TRIM(sms.name)), sms.created_at;

-- 3. Add new columns to salon_master_services (join table)
ALTER TABLE salon_master_services ADD COLUMN salon_service_id UUID REFERENCES salon_services(id);
ALTER TABLE salon_master_services ADD COLUMN price_kopecks_override INT;
ALTER TABLE salon_master_services ADD COLUMN duration_minutes_override INT;

-- 4. Populate salon_service_id by matching name within same salon
UPDATE salon_master_services sms
SET salon_service_id = ss.id,
    -- Set override only when master's price differs from catalog
    price_kopecks_override = CASE
        WHEN sms.price_kopecks != ss.price_kopecks THEN sms.price_kopecks
        ELSE NULL
    END,
    duration_minutes_override = CASE
        WHEN sms.duration_minutes != ss.duration_minutes THEN sms.duration_minutes
        ELSE NULL
    END
FROM salon_services ss
JOIN salon_masters sm ON sm.id = sms.salon_master_id
WHERE ss.salon_id = sm.salon_id
  AND LOWER(TRIM(ss.name)) = LOWER(TRIM(sms.name));

-- 5. Remove orphan rows that couldn't be matched (shouldn't happen, but safety)
DELETE FROM salon_master_services WHERE salon_service_id IS NULL AND is_active = TRUE;

-- 6. Make salon_service_id NOT NULL for active rows
-- (inactive rows may have NULL salon_service_id from old data)
ALTER TABLE salon_master_services ALTER COLUMN salon_service_id SET NOT NULL;

-- 7. Drop old columns that now live in salon_services
ALTER TABLE salon_master_services DROP COLUMN name;
ALTER TABLE salon_master_services DROP COLUMN price_kopecks;
ALTER TABLE salon_master_services DROP COLUMN duration_minutes;

-- 8. Add index on join table
CREATE INDEX idx_sm_services_salon_service ON salon_master_services(salon_service_id);

-- 9. Add unique constraint: one assignment per (master, catalog service)
ALTER TABLE salon_master_services
    ADD CONSTRAINT uq_salon_master_service UNIQUE (salon_master_id, salon_service_id);
