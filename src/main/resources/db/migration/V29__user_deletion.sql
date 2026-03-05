ALTER TABLE users DROP CONSTRAINT IF EXISTS chk_user_status;
ALTER TABLE users ADD CONSTRAINT chk_user_status
    CHECK (status IN ('ACTIVE', 'SUSPENDED', 'BANNED', 'PENDING_DELETION', 'DELETED'));

ALTER TABLE users ADD COLUMN deletion_requested_at     TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN deletion_finalized_at     TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN deletion_previous_status  TEXT;
ALTER TABLE users ADD COLUMN deletion_last_restored_at TIMESTAMPTZ;
