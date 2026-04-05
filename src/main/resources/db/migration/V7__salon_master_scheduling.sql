-- Buffer + vacation on salon_masters
ALTER TABLE salon_masters
  ADD COLUMN buffer_minutes INT NOT NULL DEFAULT 0,
  ADD COLUMN vacation_start DATE,
  ADD COLUMN vacation_end DATE;

ALTER TABLE salon_masters
  ADD CONSTRAINT chk_sm_buffer CHECK (buffer_minutes >= 0 AND buffer_minutes <= 120),
  ADD CONSTRAINT chk_sm_vacation CHECK (
    (vacation_start IS NULL AND vacation_end IS NULL) OR
    (vacation_start IS NOT NULL AND vacation_end IS NOT NULL AND vacation_end >= vacation_start)
  );

-- Schedule exceptions (DAY_OFF, CUSTOM_HOURS) — mirrors master_schedule_exceptions
CREATE TABLE salon_master_schedule_exceptions (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  salon_master_id UUID NOT NULL REFERENCES salon_masters(id) ON DELETE CASCADE,
  exception_date DATE NOT NULL,
  type TEXT NOT NULL,
  start_time TIME,
  end_time TIME,
  note TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  CONSTRAINT chk_smse_type CHECK (type IN ('DAY_OFF', 'CUSTOM_HOURS')),
  CONSTRAINT chk_smse_dayoff CHECK (type != 'DAY_OFF' OR (start_time IS NULL AND end_time IS NULL)),
  CONSTRAINT chk_smse_custom CHECK (type != 'CUSTOM_HOURS' OR (start_time IS NOT NULL AND end_time IS NOT NULL AND end_time > start_time)),
  CONSTRAINT uq_smse_date UNIQUE (salon_master_id, exception_date)
);
CREATE INDEX idx_smse_master_date ON salon_master_schedule_exceptions(salon_master_id, exception_date);

-- Time blocks (breaks, personal time) — mirrors master_time_blocks
CREATE TABLE salon_master_time_blocks (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  salon_master_id UUID NOT NULL REFERENCES salon_masters(id) ON DELETE CASCADE,
  starts_at TIMESTAMPTZ NOT NULL,
  ends_at TIMESTAMPTZ NOT NULL,
  reason TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  CONSTRAINT chk_smtb_range CHECK (ends_at > starts_at),
  CONSTRAINT chk_smtb_max_duration CHECK ((ends_at - starts_at) <= INTERVAL '24 hours')
);
CREATE INDEX idx_smtb_master_range ON salon_master_time_blocks(salon_master_id, starts_at, ends_at);
