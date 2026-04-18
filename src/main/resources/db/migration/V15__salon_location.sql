-- V15: first-class location for salons.
--
-- Mirrors master_profiles geo columns so SalonRepository.searchSalons can
-- reuse the PostGIS pattern from MasterProfileRepository.searchMasters.
-- Salons are always EXACT (they are public businesses), but we carry the
-- column anyway for a consistent contract with master search and future
-- studios / franchises.
--
-- Trigger `update_salon_location` mirrors V1's `update_master_location`:
-- keeps the geography(Point,4326) column in sync with lat/lng on every
-- INSERT / UPDATE of latitude, longitude. PostGIS + btree_gist extensions
-- are already enabled in V1, so we only add the salon-specific pieces here.

ALTER TABLE salons
    ADD COLUMN address TEXT,
    ADD COLUMN short_address TEXT,
    ADD COLUMN city TEXT,
    ADD COLUMN latitude DOUBLE PRECISION,
    ADD COLUMN longitude DOUBLE PRECISION,
    ADD COLUMN location geography(Point, 4326),
    ADD COLUMN precision_level VARCHAR(16) NOT NULL DEFAULT 'EXACT'
        CHECK (precision_level IN ('EXACT', 'GENERALIZED', 'AREA', 'NONE')),
    ADD COLUMN geo_source VARCHAR(16),
    ADD COLUMN geo_updated_at TIMESTAMP,
    ADD COLUMN access_notes JSONB;

ALTER TABLE salons
    ADD CONSTRAINT salons_coords_paired
        CHECK ((latitude IS NULL) = (longitude IS NULL));

CREATE FUNCTION public.update_salon_location() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
  IF NEW.latitude IS NOT NULL AND NEW.longitude IS NOT NULL THEN
    NEW.location := ST_SetSRID(ST_MakePoint(NEW.longitude, NEW.latitude), 4326)::geography;
  ELSE
    NEW.location := NULL;
  END IF;
  RETURN NEW;
END;
$$;

CREATE TRIGGER trg_salon_location
    BEFORE INSERT OR UPDATE OF latitude, longitude ON public.salons
    FOR EACH ROW EXECUTE FUNCTION public.update_salon_location();

CREATE INDEX idx_salons_location
    ON public.salons USING GIST (CAST(location AS geometry));

-- Backfill: any existing rows with lat/lng already set need `location`
-- populated once. We do it explicitly rather than relying on trigger re-fire,
-- because this migration adds the lat/lng columns themselves — on first apply
-- every salon row has latitude IS NULL. The UPDATE is idempotent for
-- subsequent environments (staging / prod) where earlier test data may
-- already carry coordinates.
UPDATE salons
SET location = ST_SetSRID(ST_MakePoint(longitude, latitude), 4326)::geography
WHERE latitude IS NOT NULL AND longitude IS NOT NULL AND location IS NULL;
