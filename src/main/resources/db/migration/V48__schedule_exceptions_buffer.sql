-- Schedule exceptions (day-off, custom hours) + buffer between appointments + vacation

ALTER TABLE master_profiles
    ADD COLUMN buffer_minutes INT NOT NULL DEFAULT 0
        CONSTRAINT chk_buffer_minutes CHECK (buffer_minutes >= 0 AND buffer_minutes <= 120),
    ADD COLUMN vacation_start DATE,
    ADD COLUMN vacation_end DATE,
    ADD CONSTRAINT chk_vacation_range CHECK (
        (vacation_start IS NULL AND vacation_end IS NULL) OR
        (vacation_start IS NOT NULL AND vacation_end IS NOT NULL AND vacation_end >= vacation_start)
    );

CREATE TABLE master_schedule_exceptions (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id       UUID NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    exception_date  DATE NOT NULL,
    type            TEXT NOT NULL CHECK (type IN ('DAY_OFF','CUSTOM_HOURS')),
    start_time      TIME,
    end_time        TIME,
    note            TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_custom_hours CHECK (type = 'DAY_OFF' OR (start_time IS NOT NULL AND end_time IS NOT NULL AND end_time > start_time)),
    CONSTRAINT chk_day_off_no_times CHECK (type != 'DAY_OFF' OR (start_time IS NULL AND end_time IS NULL)),
    CONSTRAINT uq_master_exception_date UNIQUE (master_id, exception_date)
);

CREATE INDEX idx_schedule_exceptions_master_date ON master_schedule_exceptions(master_id, exception_date);
