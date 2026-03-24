-- Canonical city identifier (stable key from CityRegistry)
ALTER TABLE master_profiles ADD COLUMN city_id TEXT;

CREATE INDEX idx_master_profiles_city_id ON master_profiles(city_id);
