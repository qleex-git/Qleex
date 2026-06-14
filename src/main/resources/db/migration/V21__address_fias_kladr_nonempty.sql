-- V21 — non-empty guard for the canonical address ids (2026-06).
--
-- fias_id/kladr_id (V20) are free-form external ids, so they have no enum CHECK — but an
-- empty string is never a valid id and would silently alias rows once the de-dup work keys
-- on `fias_id IS NOT NULL` / `= ?`. NULL = "no id", "" must be rejected. Cheap: every existing
-- row is NULL, so the constraints validate instantly. (Separate from V20 — V20 is already
-- applied; baseline/migrations are immutable.)

ALTER TABLE master_profiles
    ADD CONSTRAINT chk_master_profiles_fias_id_nonempty CHECK (fias_id IS NULL OR length(fias_id) > 0),
    ADD CONSTRAINT chk_master_profiles_kladr_id_nonempty CHECK (kladr_id IS NULL OR length(kladr_id) > 0);

ALTER TABLE salons
    ADD CONSTRAINT chk_salons_fias_id_nonempty CHECK (fias_id IS NULL OR length(fias_id) > 0),
    ADD CONSTRAINT chk_salons_kladr_id_nonempty CHECK (kladr_id IS NULL OR length(kladr_id) > 0);

ALTER TABLE user_saved_addresses
    ADD CONSTRAINT chk_user_saved_addresses_fias_id_nonempty CHECK (fias_id IS NULL OR length(fias_id) > 0),
    ADD CONSTRAINT chk_user_saved_addresses_kladr_id_nonempty CHECK (kladr_id IS NULL OR length(kladr_id) > 0);
