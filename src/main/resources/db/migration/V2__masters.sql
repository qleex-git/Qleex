CREATE TABLE master_profiles
(
    id           UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      UUID        NOT NULL UNIQUE REFERENCES users (id) ON DELETE CASCADE,
    display_name TEXT        NOT NULL,
    avatar_url   TEXT,
    bio          TEXT,
    city         TEXT        NOT NULL,
    is_active    BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE master_services
(
    id               UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id        UUID        NOT NULL REFERENCES master_profiles (id) ON DELETE CASCADE,
    name             TEXT        NOT NULL,
    price_kopecks    INTEGER     NOT NULL CHECK (price_kopecks >= 0),
    duration_minutes INTEGER     NOT NULL CHECK (duration_minutes > 0),
    is_active        BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE master_schedules
(
    id          UUID NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id   UUID NOT NULL REFERENCES master_profiles (id) ON DELETE CASCADE,
    day_of_week TEXT NOT NULL CHECK (day_of_week IN (
        'MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'
        )),
    start_time  TIME NOT NULL,
    end_time    TIME NOT NULL,
    CONSTRAINT chk_schedule_times CHECK (end_time > start_time)
);

CREATE TABLE master_portfolio_photos
(
    id         UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id  UUID        NOT NULL REFERENCES master_profiles (id) ON DELETE CASCADE,
    url        TEXT        NOT NULL,
    sort_order INTEGER     NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_master_profiles_user_id    ON master_profiles (user_id);
CREATE INDEX idx_master_profiles_city       ON master_profiles (city);
CREATE INDEX idx_master_profiles_is_active  ON master_profiles (is_active);
CREATE INDEX idx_master_services_master_id  ON master_services (master_id);
CREATE INDEX idx_master_schedules_master_id ON master_schedules (master_id);
CREATE INDEX idx_master_portfolio_master_id ON master_portfolio_photos (master_id);
