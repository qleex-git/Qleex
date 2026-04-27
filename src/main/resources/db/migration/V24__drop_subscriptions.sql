-- Drop the legacy `subscriptions` table.
--
-- The premium master tier has been removed from the codebase: SubscriptionService,
-- SubscriptionPlan / SubscriptionStatus enums, isPremiumMaster checks, the
-- /api/v1/admin/analytics/subscriptions endpoint, and MasterProfileDto.premium
-- field were all deleted. The table is no longer read or written. The platform
-- currently exposes a single uniform tier; any future paid tier will be modelled
-- from scratch.
--
-- Safe to drop unconditionally: only `subscriptions_master_id_fkey` references
-- master_profiles, and nothing references `subscriptions` itself. CASCADE is
-- defensive in case of dynamically-created indexes.

DROP INDEX IF EXISTS idx_subscriptions_master_status;
DROP TABLE IF EXISTS public.subscriptions CASCADE;
