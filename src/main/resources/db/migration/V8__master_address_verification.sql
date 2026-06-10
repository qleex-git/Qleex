-- V8 — master address verification flag (2026-06).
--
-- Masters who save a hand-typed (non-DaData) address, a coordinate-less address,
-- or a low-precision one are flagged NEEDS_VERIFICATION so admins can eyeball /
-- correct them in the address-verification queue. DaData/geocoded EXACT/GENERALIZED
-- addresses (and empty addresses — nothing to review) stay VERIFIED. Mirrors the
-- portfolio moderation_status pattern (enum-as-TEXT + CHECK), and the derivation
-- in MasterProfileService.deriveAddressVerification(...) must stay in sync with
-- the backfill below.

ALTER TABLE master_profiles
    ADD COLUMN address_verification TEXT NOT NULL DEFAULT 'VERIFIED';

ALTER TABLE master_profiles
    ADD CONSTRAINT master_profiles_address_verification_check
    CHECK (address_verification = ANY (ARRAY['VERIFIED'::text, 'NEEDS_VERIFICATION'::text]));

-- Backfill: flag existing rows that already look manual / low-precision so the
-- queue reflects reality on first boot (the column DEFAULT only covers the add).
UPDATE master_profiles
SET address_verification = 'NEEDS_VERIFICATION'
WHERE address IS NOT NULL AND address <> ''
  AND (
      latitude IS NULL
      OR geo_source = 'MANUAL'
      OR precision_level IN ('AREA', 'NONE')
  );

-- Partial index: the admin queue only ever scans the (small) set needing review,
-- ordered by recency. Strict subset of the table, cheap to maintain.
CREATE INDEX idx_master_profiles_address_needs_verification
    ON master_profiles (updated_at)
    WHERE address_verification = 'NEEDS_VERIFICATION';
