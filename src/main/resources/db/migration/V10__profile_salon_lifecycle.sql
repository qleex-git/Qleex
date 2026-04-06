-- Master profile lifecycle
ALTER TABLE master_profiles
  ADD COLUMN deletion_requested_at TIMESTAMPTZ,
  ADD COLUMN deletion_finalized_at TIMESTAMPTZ,
  ADD COLUMN deletion_previously_active BOOLEAN,
  ADD COLUMN deletion_last_restored_at TIMESTAMPTZ,
  ADD COLUMN deactivated_by_salon BOOLEAN NOT NULL DEFAULT FALSE;

-- Salon lifecycle
ALTER TABLE salons
  ADD COLUMN deletion_requested_at TIMESTAMPTZ,
  ADD COLUMN deletion_finalized_at TIMESTAMPTZ,
  ADD COLUMN deletion_previously_active BOOLEAN,
  ADD COLUMN deletion_last_restored_at TIMESTAMPTZ;
