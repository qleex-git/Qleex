-- Phase 4a — risk-based login detection. Persist the last successful staff-login geo so the next
-- login can be compared against it (new-location / rapid-relocation anomaly → alert + audit).
-- Additive + nullable; geoname_id is the SypexGeo/header city id (matches GeoIpResolver). No behaviour
-- change while app.auth.staff.login-risk-alerts-enabled is off (the default).

ALTER TABLE users ADD COLUMN last_login_geoname_id BIGINT;
ALTER TABLE users ADD COLUMN last_login_at TIMESTAMPTZ;
