-- V5 (2026-06-09) — denormalized rolling 30-day COMPLETED-visit count per master.
-- Powers the public "N записей за месяц" social-proof chip without a per-query
-- LATERAL scan on the hot catalog read-path. Refreshed hourly by
-- MasterBookingCountRefresher (delta-write: only changed rows). COMPLETED-only,
-- bounded both sides (completed_at in (now-30d, now]) — never counts future bookings.
-- Additive, NOT NULL DEFAULT 0 → backfilled to 0, then the first refresh fills it.

ALTER TABLE public.master_profiles
  ADD COLUMN bookings_30d_count integer NOT NULL DEFAULT 0;

COMMENT ON COLUMN public.master_profiles.bookings_30d_count IS
  'Denormalized count of COMPLETED bookings in the trailing 30 days (completed_at in (now-30d, now]). Refreshed hourly by MasterBookingCountRefresher. Public social-proof signal — completed visits only.';
