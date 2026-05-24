-- Widen the master_portfolio_photos.moderation_status CHECK constraint to
-- include the new PENDING value. The Kotlin enum
-- com.qleex.masters.enums.ModerationStatus now ships APPROVED / REJECTED /
-- PENDING (see KDoc on the enum for the product context).
--
-- Backward compatibility: existing rows are APPROVED or REJECTED and stay
-- valid under the widened constraint. The entity default remains APPROVED
-- so new auto-publish uploads behave as before; PENDING is a transitional
-- state used by ImageProcessingHandler when a photo is flagged for
-- re-review without an immediate binary decision, and by the moderation
-- digest scheduler when counting items awaiting attention.
--
-- Rollback: db/migration-rollback/V63_rollback.sql (drops + re-narrows the
-- constraint — DESTRUCTIVE if any PENDING rows exist).

ALTER TABLE master_portfolio_photos
    DROP CONSTRAINT IF EXISTS chk_portfolio_moderation_status;

ALTER TABLE master_portfolio_photos
    ADD CONSTRAINT chk_portfolio_moderation_status
    CHECK (moderation_status IN ('PENDING', 'APPROVED', 'REJECTED'));
