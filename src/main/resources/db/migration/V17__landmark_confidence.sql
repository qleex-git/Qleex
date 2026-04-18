-- V17: landmark + confidence everywhere.
--
-- Phase 1 of the Address Experience System rollout (plan melodic-wandering-chipmunk):
--
--   * landmark   — cached "Рядом с м. Тверская, Пресненский р-н" string. Computed
--                  by LandmarkService on write (via geocoder callback or
--                  nearest-neighbour lookup against public.landmarks). Used by
--                  LocationCard when confidence is low OR address is null
--                  (privacy-hidden view).
--   * confidence — geocoder's self-reported confidence in [0, 1]. Drives the
--                  `LOW_CONFIDENCE` arrival-readiness state and the "Мы не уверены
--                  в этом адресе" banner in LocationPicker Step 2.
--
-- Both are nullable — legacy rows written before Phase 1 simply have them unset,
-- and the derived services (ArrivalReadiness, LocationQuality) treat NULL as
-- "unknown" rather than failing. No backfill needed.
--
-- Rollback: drop the six columns below.

ALTER TABLE master_profiles
    ADD COLUMN landmark TEXT,
    ADD COLUMN confidence DOUBLE PRECISION
        CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1));

ALTER TABLE salons
    ADD COLUMN landmark TEXT,
    ADD COLUMN confidence DOUBLE PRECISION
        CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1));

ALTER TABLE user_saved_addresses
    ADD COLUMN landmark TEXT,
    ADD COLUMN confidence DOUBLE PRECISION
        CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1));
