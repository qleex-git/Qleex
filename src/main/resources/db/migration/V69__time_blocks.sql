-- T4-3: Intraday time blocks for masters

CREATE TABLE master_time_blocks (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    master_id   UUID NOT NULL REFERENCES master_profiles(id) ON DELETE CASCADE,
    starts_at   TIMESTAMPTZ NOT NULL,
    ends_at     TIMESTAMPTZ NOT NULL,
    reason      TEXT CHECK (reason IS NULL OR char_length(reason) <= 100),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT chk_time_block_range CHECK (ends_at > starts_at),
    CONSTRAINT chk_time_block_max_duration CHECK (ends_at - starts_at <= INTERVAL '24 hours'),

    EXCLUDE USING GIST (
        master_id WITH =,
        tstzrange(starts_at, ends_at, '[)') WITH &&
    )
);

CREATE INDEX idx_time_blocks_master_range ON master_time_blocks (master_id, starts_at, ends_at);
