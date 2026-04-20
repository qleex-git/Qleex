-- V21: widen remaining INT money columns to BIGINT.
--
-- Why: V19/V20 covered payments, refunds, and payouts, but the re-audit
-- (2026-04-20 N8) surfaced 16 more `*_kopecks` columns across 12 tables
-- still stored as INTEGER. Repository SUM aggregates already return BIGINT,
-- and the Int entity fields triggered per-row `.toLong()` boilerplate plus
-- latent overflow risk for cumulative analytics (package totals, gift-card
-- balances, promo caps, per-salon revenue). Aligning everything on BIGINT
-- removes the trap for good.
--
-- Tables/columns affected (16 columns / 12 tables):
--   booking_services       (1): price_kopecks
--   bookings               (3): service_price_snapshot_kopecks, discount_amount_kopecks, gift_card_amount_kopecks
--   client_packages        (1): price_kopecks
--   gift_card_usages       (1): amount_kopecks
--   gift_cards             (2): amount_kopecks, balance_kopecks
--   master_services        (1): price_kopecks
--   promo_codes            (2): discount_cap_kopecks, min_order_kopecks
--   promo_usages           (1): discount_kopecks
--   salon_master_services  (1): price_kopecks_override
--   salon_services         (1): price_kopecks
--   service_packages       (1): price_kopecks
--   service_variants       (1): price_kopecks
--
-- ALTER ... TYPE BIGINT requires a full table rewrite under AccessExclusive lock.
-- Acceptable in current pre-prod state (tables are small). For a heavy prod
-- dataset this would need a multi-step copy-and-swap migration; flag if this
-- migration is run against a heavy live database.

ALTER TABLE public.booking_services
    ALTER COLUMN price_kopecks TYPE BIGINT;

ALTER TABLE public.bookings
    ALTER COLUMN service_price_snapshot_kopecks TYPE BIGINT,
    ALTER COLUMN discount_amount_kopecks TYPE BIGINT,
    ALTER COLUMN gift_card_amount_kopecks TYPE BIGINT;

ALTER TABLE public.client_packages
    ALTER COLUMN price_kopecks TYPE BIGINT;

ALTER TABLE public.gift_card_usages
    ALTER COLUMN amount_kopecks TYPE BIGINT;

ALTER TABLE public.gift_cards
    ALTER COLUMN amount_kopecks TYPE BIGINT,
    ALTER COLUMN balance_kopecks TYPE BIGINT;

ALTER TABLE public.master_services
    ALTER COLUMN price_kopecks TYPE BIGINT;

ALTER TABLE public.promo_codes
    ALTER COLUMN discount_cap_kopecks TYPE BIGINT,
    ALTER COLUMN min_order_kopecks TYPE BIGINT;

ALTER TABLE public.promo_usages
    ALTER COLUMN discount_kopecks TYPE BIGINT;

ALTER TABLE public.salon_master_services
    ALTER COLUMN price_kopecks_override TYPE BIGINT;

ALTER TABLE public.salon_services
    ALTER COLUMN price_kopecks TYPE BIGINT;

ALTER TABLE public.service_packages
    ALTER COLUMN price_kopecks TYPE BIGINT;

ALTER TABLE public.service_variants
    ALTER COLUMN price_kopecks TYPE BIGINT;
