-- Rollback for V57_09__notif_opt_out_unique_constraint.sql.
-- Drops the UNIQUE constraint. Use ONLY if the constraint is actively
-- causing INSERT failures and emergency unblock is needed; revisit the
-- dedup pre-step (V57_08) afterwards.

SET LOCAL lock_timeout = '5s';

ALTER TABLE notification_category_opt_outs
  DROP CONSTRAINT IF EXISTS uq_notification_opt_out_user_category;
