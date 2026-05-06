-- V33 — platform fee promotion: 5% canonical default + per-master 0% promo window.
--
-- Why this migration exists
--   Until now `platform_fee_percent` defaulted to 0 (V1__init.sql:433). The
--   landing page promises «комиссия 5%» publicly while the database is silently
--   handing every new master a 0% rate. This is a data/copy mismatch that will
--   bite us as soon as the first paid booking is settled — `Payment` snapshots
--   the fee at booking time, so a master created before this migration would
--   pay 0% forever on the platform's behalf.
--
--   Strategy A from the marketing plan: make 5% the canonical post-promo rate,
--   and surface a per-master 90-day promo window (0% effective fee) that the
--   master discovers only after onboarding. Founding masters keep 0% lifetime
--   by setting platform_fee_percent = 0 AND fee_promotion_ends_at = NULL via
--   the admin UI — no public banner, just private outreach.
--
-- Effective-fee semantics
--   if fee_promotion_ends_at IS NOT NULL AND fee_promotion_ends_at > now()
--       → effective = 0%   (active promo, regardless of platform_fee_percent)
--   else
--       → effective = platform_fee_percent
--
--   This is computed at booking-creation time and snapshotted into
--   payments.platform_fee_percent_snapshot — past bookings remain priced at
--   their original rate even if promo ends or admin retunes the master's fee.
--
-- Backfill posture
--   Every existing master_profiles row with platform_fee_percent = 0 is
--   migrated to 5.00. There are no production masters yet, only demo seed
--   data, so this is safe. Founding masters (none in prod today) would have
--   been set to 0 explicitly post-migration via PATCH /admin/.../platform-fee.
--   We do NOT backfill fee_promotion_ends_at for existing rows — they're
--   pre-launch demo data and giving them a phantom promo window would skew
--   any future analytics on activation cohorts.

ALTER TABLE master_profiles
    ALTER COLUMN platform_fee_percent SET DEFAULT 5.00;

ALTER TABLE master_profiles
    ADD COLUMN fee_promotion_ends_at TIMESTAMPTZ NULL;

ALTER TABLE master_profiles
    ADD COLUMN fee_promotion_t7_sent_at TIMESTAMPTZ NULL;

UPDATE master_profiles
SET platform_fee_percent = 5.00
WHERE platform_fee_percent = 0;

-- Partial index supports the daily T-7 expiry scheduler (FeePromotionExpiryScheduler):
-- it scans masters with fee_promotion_ends_at between now+6d and now+7d to send
-- "promo ending soon" notifications. Partial keeps the index small (most rows
-- never have an active promo — Founding masters are NULL, expired promos stay
-- as historical NOT-NULL but the cron filters them out by date range anyway,
-- and the index size is dominated by currently-active promos which is the hot set).
CREATE INDEX idx_master_profiles_active_promotion
    ON master_profiles (fee_promotion_ends_at)
    WHERE fee_promotion_ends_at IS NOT NULL;

COMMENT ON COLUMN master_profiles.fee_promotion_ends_at IS
    'Per-master 0%-commission promo deadline. While now() < this timestamp the effective platform fee is 0% regardless of platform_fee_percent. NULL = no active promo (either Founding lifetime where platform_fee_percent is also 0, or the 90-day promo has been cleared by admin).';

COMMENT ON COLUMN master_profiles.fee_promotion_t7_sent_at IS
    'Idempotency timestamp for the T-7 promo expiry notification. Set when FeePromotionExpiryScheduler dispatches the "ends in a week" reminder; the cron skips rows where this is non-null. Cleared when the admin sets a new fee_promotion_ends_at via PATCH /admin/.../fee-promotion so the next promo gets its own reminder.';

COMMENT ON INDEX idx_master_profiles_active_promotion IS
    'Backs FeePromotionExpiryScheduler T-7 notification cron. Partial — only rows with a non-null promo deadline are indexed.';
