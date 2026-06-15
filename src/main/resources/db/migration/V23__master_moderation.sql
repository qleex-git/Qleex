-- Master-profile moderation (approval before going live).
--
-- A new master profile enters a PENDING moderation queue and is NOT publicly
-- visible until an admin approves it the first time. DEFAULT 'APPROVED' keeps
-- every existing prod master row live — this is purely additive and the whole
-- feature is config-revertible via app.masters.moderation.enabled.
--
-- Status model: PENDING | APPROVED | REJECTED | BLOCKED
--   create (flag ON)  -> PENDING
--   PENDING  approve   -> APPROVED   (public)
--   PENDING  reject    -> REJECTED   (category + note; master can resubmit)
--   REJECTED edit+save -> PENDING    (auto-resubmit)
--   any      block     -> BLOCKED    (permanent; cancels future bookings)

ALTER TABLE master_profiles
    ADD COLUMN moderation_status VARCHAR(16) NOT NULL DEFAULT 'APPROVED'
        CHECK (moderation_status IN ('PENDING', 'APPROVED', 'REJECTED', 'BLOCKED')),
    ADD COLUMN moderation_reason_category VARCHAR(40),
    ADD COLUMN moderation_reason_note TEXT,
    ADD COLUMN submitted_at TIMESTAMPTZ,
    ADD COLUMN moderated_at TIMESTAMPTZ,
    ADD COLUMN moderated_by UUID REFERENCES users(id);

-- Every FK is indexed (DB-review convention).
CREATE INDEX idx_master_profiles_moderated_by ON master_profiles (moderated_by);

-- Moderation queue (oldest-first): partial index over the only status the
-- admin queue scans, ordered by submission time.
CREATE INDEX idx_master_profiles_pending ON master_profiles (submitted_at)
    WHERE moderation_status = 'PENDING';
