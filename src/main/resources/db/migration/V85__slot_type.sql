-- V85 — «тип слотов»: WHICH candidate starts the slot engine enumerates inside a
-- working window. Optional continuation of «шаг записи» (V83 / V84).
--
--   FIXED  — even grid anchored on the window start, stepped by slot_step_minutes.
--            The historical behaviour and the default: an existing row's slot list
--            is byte-identical to what it was before this column existed.
--   PACKED — candidate starts are the window start plus the first legal moment
--            after each existing booking in that window (booking end + buffer), so
--            a new appointment lands flush against a neighbour instead of carving
--            an unusable gap out of the day. slot_step_minutes is not applied in
--            this mode (the anchors are real appointment ends, not grid points).
--
-- The type changes ONLY the enumerated starts. Buffer, min_advance_minutes,
-- max_bookings_per_day, time blocks, recurring breaks and the anti-double-booking
-- EXCLUDE USING gist all keep applying to each candidate unchanged.
--
-- Enum-as-TEXT + CHECK, matching @Enumerated(EnumType.STRING) — the convention
-- for every enum in this schema.
--
-- Both tables get it, for the same reason V84 gave a salon master their own step:
-- a SalonMaster owns their calendar (own schedule, own buffer, own vacation), so
-- the packing decision is theirs and not the salon owner's.

ALTER TABLE master_profiles
    ADD COLUMN slot_type text NOT NULL DEFAULT 'FIXED';

ALTER TABLE master_profiles
    ADD CONSTRAINT master_profiles_slot_type_check
        CHECK (slot_type IN ('FIXED', 'PACKED')) NOT VALID;

ALTER TABLE master_profiles
    VALIDATE CONSTRAINT master_profiles_slot_type_check;

COMMENT ON COLUMN master_profiles.slot_type IS
    'Тип слотов: FIXED = ровная сетка от начала окна с шагом slot_step_minutes (по умолчанию), PACKED = старты прилипают к концам существующих записей (+буфер).';

ALTER TABLE salon_masters
    ADD COLUMN slot_type text NOT NULL DEFAULT 'FIXED';

ALTER TABLE salon_masters
    ADD CONSTRAINT salon_masters_slot_type_check
        CHECK (slot_type IN ('FIXED', 'PACKED')) NOT VALID;

ALTER TABLE salon_masters
    VALIDATE CONSTRAINT salon_masters_slot_type_check;

COMMENT ON COLUMN salon_masters.slot_type IS
    'Тип слотов: FIXED = ровная сетка от начала окна с шагом slot_step_minutes (по умолчанию), PACKED = старты прилипают к концам существующих записей (+буфер).';
