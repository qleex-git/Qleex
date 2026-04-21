-- Final audit fixes (2026-04-21): DB-B1, DB-H1, DB-H2, DB-H3.
--
-- Scope (all tied to the same deployment window):
--   B1: add salon-master GIST exclude (double-booking race)
--   H1: index three previously-unindexed FKs on bookings
--   H2: add bookings.no_show_at — same "don't filter on updated_at" lesson
--       the V22 fix applied to cancelled_at
--   H3: widen three timestamp columns from TIMESTAMP to TIMESTAMPTZ
--
-- All changes are additive; the app release that adopts them can roll out
-- in either order with the migration because old code still works against
-- the widened types and ignored columns, and new code reads the new state.

-- ─── B1: salon-master double-booking constraint ──────────────────────
-- V6 added salon_master_id + GIST range index for queries, but no EXCLUDE
-- constraint — so two concurrent create-booking calls with the same
-- salon_master could both pass the app-level "is the slot free?" check
-- and both commit. Mirror the no_master_double_booking pattern (V1 line
-- 1256) applied to salon_master_id. CANCELLED rows are excluded via the
-- predicate, same as the master constraint.
ALTER TABLE public.bookings
    ADD CONSTRAINT no_salon_master_double_booking
    EXCLUDE USING gist (
        salon_master_id WITH =,
        tstzrange(starts_at, ends_at, '[)') WITH &&
    )
    WHERE (salon_master_id IS NOT NULL AND status <> 'CANCELLED');

-- ─── H1: unindexed FKs on bookings ───────────────────────────────────
-- Promo-code analytics, gift-card redemption queries, and client-package
-- usage queries all filtered by these columns and scanned the full
-- bookings table. Partial indexes keep the cost proportional to the
-- (small) set of bookings that actually carry a promo/gift/package.
CREATE INDEX IF NOT EXISTS idx_bookings_promo_code_id
    ON public.bookings (promo_code_id)
    WHERE promo_code_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_bookings_gift_card_id
    ON public.bookings (gift_card_id)
    WHERE gift_card_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_bookings_client_package_id
    ON public.bookings (client_package_id)
    WHERE client_package_id IS NOT NULL;

-- ─── H2: no_show_at column + backfill + supporting index ─────────────
-- Re-run of V22's cancelled_at fix for NO_SHOW. The V22 comment explains
-- why updated_at is unreliable (master notes, reminder flags, aftercare
-- all bump it). countNoShowsByClientSince / countRecentNoShowsByClientIds
-- feed deposit-policy decisions, so an inflated count is customer-facing.
ALTER TABLE public.bookings
    ADD COLUMN IF NOT EXISTS no_show_at TIMESTAMP WITH TIME ZONE;

-- Backfill existing NO_SHOW rows from updated_at. Good enough for historic
-- data (updated_at IS the NO_SHOW timestamp for already-marked bookings
-- that have not been edited since); new NO_SHOW transitions will set
-- no_show_at explicitly (see BookingLifecycleCommandService + scheduler).
UPDATE public.bookings
    SET no_show_at = updated_at
    WHERE status = 'NO_SHOW' AND no_show_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_bookings_client_no_show_at
    ON public.bookings (client_id, no_show_at)
    WHERE status = 'NO_SHOW';

-- ─── H3: TIMESTAMP → TIMESTAMPTZ on three columns ────────────────────
-- Rest of the schema uses TIMESTAMPTZ; these three defaulted to
-- TIMESTAMP (no timezone), which stores values in the server's local
-- clock with no offset. If the DB server TZ ≠ UTC or changes, the
-- stored values become ambiguous. Interpreting existing rows as UTC
-- matches how Java's Instant wrote them via JDBC.
ALTER TABLE public.user_saved_addresses
    ALTER COLUMN created_at TYPE TIMESTAMP WITH TIME ZONE USING created_at AT TIME ZONE 'UTC',
    ALTER COLUMN updated_at TYPE TIMESTAMP WITH TIME ZONE USING updated_at AT TIME ZONE 'UTC';

ALTER TABLE public.salons
    ALTER COLUMN geo_updated_at TYPE TIMESTAMP WITH TIME ZONE USING geo_updated_at AT TIME ZONE 'UTC';
