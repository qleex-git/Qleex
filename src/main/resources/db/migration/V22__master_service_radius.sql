-- V22 — at-home service radius for masters (2026-06).
--
-- Mobile/at-home masters (profile address = their base) advertise how far they travel.
-- Nullable: NULL = no at-home service / not set; a value = "выезжает в радиусе N км" shown on
-- the public profile and usable by the catalog to flag in-range masters for a client's
-- location. Enforcement at booking time is intentionally NOT wired here — bookings carry no
-- client location yet (no at-home-booking model), so there is nothing to gate against; that
-- is a separate future feature. Bounded 1..200 km. Additive, no backfill.

ALTER TABLE master_profiles
    ADD COLUMN service_radius_km integer;

ALTER TABLE master_profiles
    ADD CONSTRAINT chk_master_profiles_service_radius_km
    CHECK (service_radius_km IS NULL OR (service_radius_km >= 1 AND service_radius_km <= 200));
