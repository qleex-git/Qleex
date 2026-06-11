-- V10 — reconcile address_verification with deriveAddressVerification (2026-06).
--
-- The V8 backfill predicate diverged from the runtime derivation
-- (MasterProfileService.deriveAddressVerification) in two ways:
--   1. It only considered rows with a non-blank address (address IS NOT NULL AND
--      address <> ''), so a blank-address row that DID carry low-trust coordinates
--      was left VERIFIED, whereas the code grades it NEEDS_VERIFICATION — and would
--      re-flag it on the master's next save (latent persisted-vs-code drift).
--   2. It blacklisted only geo_source = 'MANUAL', but the derivation was later
--      hardened to a WHITELIST (trusted = GEOCODER or BROWSER). IMPORT-sourced
--      coordinates were therefore left VERIFIED by the backfill yet are low-trust
--      at runtime.
--
-- Recompute the flag for EVERY row to match deriveAddressVerification exactly, so
-- the persisted state can no longer drift from the code. This applies in deploy
-- order immediately after V8/V9 — before the app serves traffic or any admin can
-- APPROVE an address — so a durable admin approval (VERIFIED on a still-MANUAL
-- address, preserved by applyGeoFields' geoChanged guard) is never clobbered.
--
-- Mirrors the code precisely:
--   if address blank AND no coords            -> VERIFIED (nothing to review)
--   else lowTrust = !hasCoords || !trusted || precision in (AREA, NONE)
--        trusted  = geo_source in (GEOCODER, BROWSER)
--        hasCoords = latitude IS NOT NULL

UPDATE master_profiles
SET address_verification = CASE
    WHEN (address IS NULL OR btrim(address) = '') AND latitude IS NULL
        THEN 'VERIFIED'
    WHEN latitude IS NULL
         OR geo_source IS NULL
         OR (geo_source <> 'GEOCODER' AND geo_source <> 'BROWSER')
         OR precision_level IN ('AREA', 'NONE')
        THEN 'NEEDS_VERIFICATION'
    ELSE 'VERIFIED'
END
WHERE address_verification <> CASE
    WHEN (address IS NULL OR btrim(address) = '') AND latitude IS NULL
        THEN 'VERIFIED'
    WHEN latitude IS NULL
         OR geo_source IS NULL
         OR (geo_source <> 'GEOCODER' AND geo_source <> 'BROWSER')
         OR precision_level IN ('AREA', 'NONE')
        THEN 'NEEDS_VERIFICATION'
    ELSE 'VERIFIED'
END;
