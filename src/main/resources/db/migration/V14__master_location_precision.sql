-- V14: add Location OS fields to master_profiles
--
-- Phase 2 of the Location OS rollout (docs/location-surface-audit.md):
--   * precision_level — how precise the stored coords are allowed to be
--                       when shown publicly (EXACT / GENERALIZED / AREA / NONE).
--                       Defaults GENERALIZED for newly-created INDIVIDUAL
--                       masters; EXACT for salon members / studios — see
--                       backfill block below.
--   * short_address   — optional cached form for chips/cards.
--   * access_notes    — JSONB with entrance/floor/apartment/intercom/
--                       parkingHint/comment. Served to the client only
--                       after booking confirmation (Phase 5 enforcement).
--
-- CHECK constraint: coordinates must be a pair (both NULL or both NOT NULL).
-- This mirrors the client-side Location invariant.
--
-- Migration is additive only: rollback = drop these three columns.

ALTER TABLE master_profiles
    ADD COLUMN precision_level VARCHAR(16) NOT NULL DEFAULT 'EXACT'
        CHECK (precision_level IN ('EXACT', 'GENERALIZED', 'AREA', 'NONE')),
    ADD COLUMN short_address TEXT,
    ADD COLUMN access_notes JSONB;

ALTER TABLE master_profiles
    ADD CONSTRAINT master_profiles_coords_paired
        CHECK ((latitude IS NULL) = (longitude IS NULL));

-- Backfill: INDIVIDUAL masters without a salon start as GENERALIZED so the
-- anonymous catalog view does not leak their home location until they
-- explicitly opt into EXACT on profile edit.
UPDATE master_profiles
SET precision_level = 'GENERALIZED'
WHERE profile_type = 'INDIVIDUAL'
  AND salon_id IS NULL
  AND latitude IS NOT NULL;
