-- City-requests queue index.
--
-- Masters who register with an off-platform city ("моего города нет в списке") are
-- stored with city_id = NULL — the typed, DaData-verified city name lives in `city`,
-- but it has no CityRegistry entry yet. Such profiles are FORCED to DRAFT in
-- MasterProfileService.createProfile, so they stay off every public surface (catalog
-- visibility keys off moderation_status = 'APPROVED', never city_id) until the city
-- is launched. The admin city-requests view lists them newest-first to gauge demand.
--
-- This partial index backs findAllByCityIdIsNullAndIsActiveTrueOrderByCreatedAtDesc
-- so that scan never touches the full table. Purely additive — no backfill: every
-- existing master resolved to a CityRegistry id, so `city_id IS NULL` matches zero
-- rows today.

CREATE INDEX idx_master_profiles_city_pending
    ON master_profiles (created_at DESC)
    WHERE city_id IS NULL AND is_active = true;
