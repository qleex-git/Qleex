-- Rollback for V63__portfolio_moderation_pending.sql.
-- DESTRUCTIVE if any rows are currently in moderation_status='PENDING':
-- the narrowed CHECK constraint will refuse them. Inspect first:
--
--   SELECT COUNT(*) FROM master_portfolio_photos WHERE moderation_status = 'PENDING';
--
-- If non-zero, decide policy (most common: bulk APPROVE the PENDING rows
-- before running this) and re-run.

UPDATE master_portfolio_photos
   SET moderation_status = 'APPROVED'
 WHERE moderation_status = 'PENDING';

ALTER TABLE master_portfolio_photos
    DROP CONSTRAINT IF EXISTS chk_portfolio_moderation_status;

ALTER TABLE master_portfolio_photos
    ADD CONSTRAINT chk_portfolio_moderation_status
    CHECK (moderation_status = ANY (ARRAY['APPROVED'::text, 'REJECTED'::text]));
