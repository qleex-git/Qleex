-- V83 — «шаг записи»: the offset between two candidate free slots, declared
-- per master profile instead of the engine-wide constant it used to be
-- (`SlotEngine.SLOT_STEP_MINUTES = 15L`, now `DEFAULT_SLOT_STEP_MINUTES`).
--
-- Why it is a master setting: a 15-minute grid is right for a manicure but wrong
-- for a 2-hour colouring — that master gets a wall of 09:00 / 09:15 / 09:30 …
-- offsets that all resolve to the same working day and only fragment their
-- calendar. Masters pick the cadence their services actually snap to.
--
-- NOT NULL with default 15, which is exactly the old hardcoded step: every
-- existing master's slot grid is unchanged by this migration.
--
-- Bounded to the six values the UI offers via a CHECK (enum-like scalar, same
-- pattern as the other value-constrained columns in the baseline). The set is
-- mirrored in `com.qleex.common.validation.ALLOWED_SLOT_STEP_MINUTES` and
-- enforced at the API edge by `@ValidSlotStep` (the engine holds only the
-- default, `SlotEngine.DEFAULT_SLOT_STEP_MINUTES`); the CHECK is the last line
-- of defence for anything
-- that writes the column outside the service (imports, admin SQL, backfills).
ALTER TABLE master_profiles
    ADD COLUMN slot_step_minutes integer NOT NULL DEFAULT 15;

-- Two-step so the CHECK never takes ACCESS EXCLUSIVE for a full table scan:
-- ADD ... NOT VALID is a catalog-only change (new rows are still checked),
-- VALIDATE takes only SHARE UPDATE EXCLUSIVE. Free here — every existing row
-- got the DEFAULT 15 above and satisfies the predicate trivially — but this is
-- the shape to copy when the table is big.
ALTER TABLE master_profiles
    ADD CONSTRAINT master_profiles_slot_step_minutes_check
        CHECK (slot_step_minutes IN (5, 10, 15, 20, 30, 60)) NOT VALID;

ALTER TABLE master_profiles
    VALIDATE CONSTRAINT master_profiles_slot_step_minutes_check;

COMMENT ON COLUMN master_profiles.slot_step_minutes IS
    'Шаг записи в минутах (5/10/15/20/30/60). Offset between candidate slot starts within a working window; 15 = legacy engine default.';
