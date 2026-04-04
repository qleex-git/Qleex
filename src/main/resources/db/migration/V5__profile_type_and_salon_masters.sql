-- Profile type on master_profiles
ALTER TABLE master_profiles
    ADD COLUMN profile_type TEXT NOT NULL DEFAULT 'INDIVIDUAL';

ALTER TABLE master_profiles
    ADD CONSTRAINT chk_profile_type
    CHECK (profile_type IN ('INDIVIDUAL', 'SALON_OWNER'));

-- Backfill existing salon owners
UPDATE master_profiles mp
SET profile_type = 'SALON_OWNER'
WHERE EXISTS (
    SELECT 1 FROM salons s WHERE s.owner_id = mp.user_id AND s.is_active = true
);

-- Salon description
ALTER TABLE salons ADD COLUMN description TEXT;

-- Virtual salon masters
CREATE TABLE salon_masters (
    id UUID DEFAULT gen_random_uuid() PRIMARY KEY,
    salon_id UUID NOT NULL REFERENCES salons(id) ON DELETE CASCADE,
    display_name TEXT NOT NULL,
    avatar_url TEXT,
    bio TEXT,
    sort_order INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_salon_masters_salon ON salon_masters(salon_id);

-- Virtual salon master schedules
CREATE TABLE salon_master_schedules (
    id UUID DEFAULT gen_random_uuid() PRIMARY KEY,
    salon_master_id UUID NOT NULL REFERENCES salon_masters(id) ON DELETE CASCADE,
    day_of_week TEXT NOT NULL CHECK (day_of_week IN ('MONDAY','TUESDAY','WEDNESDAY','THURSDAY','FRIDAY','SATURDAY','SUNDAY')),
    start_time TIME NOT NULL,
    end_time TIME NOT NULL
);
CREATE INDEX idx_sm_schedules_master ON salon_master_schedules(salon_master_id);

-- Virtual salon master services
CREATE TABLE salon_master_services (
    id UUID DEFAULT gen_random_uuid() PRIMARY KEY,
    salon_master_id UUID NOT NULL REFERENCES salon_masters(id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    price_kopecks INT NOT NULL,
    duration_minutes INT NOT NULL DEFAULT 60,
    sort_order INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_sm_services_master ON salon_master_services(salon_master_id);
