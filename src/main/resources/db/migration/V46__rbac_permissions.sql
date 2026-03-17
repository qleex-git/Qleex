-- Expand users.role CHECK to include SUPER_ADMIN and FINANCE
DO $$ BEGIN
    EXECUTE (SELECT 'ALTER TABLE users DROP CONSTRAINT ' || conname
        FROM pg_constraint WHERE conrelid = 'users'::regclass AND contype = 'c'
          AND pg_get_constraintdef(oid) LIKE '%role%' LIMIT 1);
EXCEPTION WHEN OTHERS THEN NULL;
END $$;

ALTER TABLE users ADD CONSTRAINT chk_user_role
    CHECK (role IN ('CLIENT','MASTER','ADMIN','SUPPORT','SUPER_ADMIN','FINANCE'));

-- Richer audit: reason and request_id
ALTER TABLE audit_events ADD COLUMN IF NOT EXISTS reason TEXT;
ALTER TABLE audit_events ADD COLUMN IF NOT EXISTS request_id TEXT;
CREATE INDEX IF NOT EXISTS idx_audit_events_action ON audit_events (action);
