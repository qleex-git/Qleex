-- Feature #13 (Граница / анти-выгорание) — per-master daily booking cap.
--
-- NULL = unlimited, and is the default → the feature is completely inert until a
-- master explicitly opts in (no feature flag needed). Stored values are 1..50;
-- the "no limit" choice (0 from the UI) is mapped back to NULL in the service layer.
ALTER TABLE public.master_profiles
    ADD COLUMN max_bookings_per_day integer;

ALTER TABLE public.master_profiles
    ADD CONSTRAINT chk_max_bookings_per_day
    CHECK (max_bookings_per_day IS NULL OR (max_bookings_per_day >= 1 AND max_bookings_per_day <= 50));
