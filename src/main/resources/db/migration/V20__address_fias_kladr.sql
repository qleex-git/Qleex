-- V20 — canonical address ids (FIAS / KLADR) on every geocoded address (2026-06).
--
-- DaData returns a stable fias_id (FIAS GUID) + kladr_id for a resolved address. Storing
-- them lets us de-dup addresses, keep a provider-independent canonical key, and survive a
-- future geocoder swap. Additive + nullable (legacy rows stay null until re-saved); no
-- backfill. Free-form external ids → no CHECK. No index yet — nothing queries them until
-- the de-dup work lands (avoid speculative indexes per the DB-review convention).

ALTER TABLE master_profiles
    ADD COLUMN fias_id text,
    ADD COLUMN kladr_id text;

ALTER TABLE salons
    ADD COLUMN fias_id text,
    ADD COLUMN kladr_id text;

ALTER TABLE user_saved_addresses
    ADD COLUMN fias_id text,
    ADD COLUMN kladr_id text;
