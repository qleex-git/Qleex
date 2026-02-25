-- Analytics events: raw events from frontend
CREATE TABLE analytics_events (
    id          UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    event_name  TEXT        NOT NULL,
    user_id     UUID        REFERENCES users (id) ON DELETE SET NULL,
    session_id  TEXT,
    properties  JSONB,
    page_url    TEXT,
    referrer    TEXT,
    device_type TEXT,
    platform    TEXT,
    ip_address  TEXT,
    user_agent  TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_analytics_events_created_at ON analytics_events (created_at);
CREATE INDEX idx_analytics_events_event_name ON analytics_events (event_name);
CREATE INDEX idx_analytics_events_user_id ON analytics_events (user_id);
CREATE INDEX idx_analytics_events_session_id ON analytics_events (session_id);
CREATE INDEX idx_analytics_events_name_created ON analytics_events (event_name, created_at);

-- Daily stats: pre-aggregated daily statistics
CREATE TABLE daily_stats (
    id                   UUID        NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    stat_date            DATE        NOT NULL UNIQUE,
    new_users            INTEGER     NOT NULL DEFAULT 0,
    active_users         INTEGER     NOT NULL DEFAULT 0,
    users_by_provider    JSONB,
    bookings_created     INTEGER     NOT NULL DEFAULT 0,
    bookings_confirmed   INTEGER     NOT NULL DEFAULT 0,
    bookings_completed   INTEGER     NOT NULL DEFAULT 0,
    bookings_cancelled   INTEGER     NOT NULL DEFAULT 0,
    bookings_no_show     INTEGER     NOT NULL DEFAULT 0,
    avg_lead_time_minutes  DOUBLE PRECISION,
    avg_confirm_minutes    DOUBLE PRECISION,
    active_masters       INTEGER     NOT NULL DEFAULT 0,
    new_masters          INTEGER     NOT NULL DEFAULT 0,
    funnel_page_view     INTEGER     NOT NULL DEFAULT 0,
    funnel_master_viewed INTEGER     NOT NULL DEFAULT 0,
    funnel_booking_started INTEGER   NOT NULL DEFAULT 0,
    funnel_booking_confirmed INTEGER NOT NULL DEFAULT 0,
    funnel_booking_success INTEGER   NOT NULL DEFAULT 0,
    web_sessions         INTEGER     NOT NULL DEFAULT 0,
    telegram_sessions    INTEGER     NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Hourly booking stats: hourly distribution of bookings
CREATE TABLE hourly_booking_stats (
    id               UUID    NOT NULL PRIMARY KEY DEFAULT gen_random_uuid(),
    stat_date        DATE    NOT NULL,
    hour_of_day      INTEGER NOT NULL CHECK (hour_of_day >= 0 AND hour_of_day <= 23),
    bookings_created INTEGER NOT NULL DEFAULT 0,
    UNIQUE (stat_date, hour_of_day)
);
