-- V84 — «шаг записи» for SALON masters, the counterpart of V83 (which added the
-- same column to `master_profiles`).
--
-- Why a column of its own rather than reading the salon owner's step: a
-- SalonMaster is a real person with their own schedule, own buffer and own
-- vacation (`salon_masters.buffer_minutes` / `vacation_start`), and the owner's
-- `master_profiles.slot_step_minutes` configures the OWNER's calendar. Borrowing
-- it would impose one team member's cadence on everybody in the salon — a
-- colourist on a 60-minute rhythm would silently fragment the manicurist's day.
-- Until this migration the salon path fell back to the engine-wide default 15
-- (see the comment it replaces in
-- `SlotAvailabilityService.getAvailableSlotsForSalonMaster`).
--
-- NOT NULL DEFAULT 15 — exactly the default the salon path was already using, so
-- every existing salon master's slot grid is unchanged by this migration.
ALTER TABLE salon_masters
    ADD COLUMN slot_step_minutes integer NOT NULL DEFAULT 15;

-- Same lock-cheap two-step shape as V83: ADD ... NOT VALID is catalog-only (new
-- rows are still checked), VALIDATE takes SHARE UPDATE EXCLUSIVE instead of
-- ACCESS EXCLUSIVE. Free here (every row just got the DEFAULT), but this is the
-- shape to copy on a big table.
ALTER TABLE salon_masters
    ADD CONSTRAINT salon_masters_slot_step_minutes_check
        CHECK (slot_step_minutes IN (5, 10, 15, 20, 30, 60)) NOT VALID;

ALTER TABLE salon_masters
    VALIDATE CONSTRAINT salon_masters_slot_step_minutes_check;

COMMENT ON COLUMN salon_masters.slot_step_minutes IS
    'Шаг записи в минутах (5/10/15/20/30/60). Offset between candidate slot starts within a working window; 15 = legacy engine default. Per salon master — deliberately NOT inherited from the salon owner''s profile.';
