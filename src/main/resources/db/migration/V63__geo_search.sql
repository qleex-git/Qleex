CREATE EXTENSION IF NOT EXISTS postgis;

ALTER TABLE master_profiles
  ADD COLUMN address TEXT,
  ADD COLUMN latitude DOUBLE PRECISION,
  ADD COLUMN longitude DOUBLE PRECISION,
  ADD COLUMN location GEOGRAPHY(POINT, 4326),
  ADD COLUMN geo_source TEXT DEFAULT NULL CHECK (geo_source IN ('MANUAL', 'BROWSER', 'GEOCODER', 'IMPORT')),
  ADD COLUMN geo_updated_at TIMESTAMPTZ;

CREATE INDEX idx_master_profiles_location ON master_profiles USING GIST(location::geometry);

CREATE OR REPLACE FUNCTION update_master_location() RETURNS TRIGGER AS $$
BEGIN
  IF NEW.latitude IS NOT NULL AND NEW.longitude IS NOT NULL THEN
    NEW.location := ST_SetSRID(ST_MakePoint(NEW.longitude, NEW.latitude), 4326)::geography;
  ELSE
    NEW.location := NULL;
  END IF;
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_master_location
  BEFORE INSERT OR UPDATE OF latitude, longitude ON master_profiles
  FOR EACH ROW EXECUTE FUNCTION update_master_location();
