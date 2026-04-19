-- V19: widen money columns from INTEGER to BIGINT on payments and refunds.
--
-- Why: INT caps at ~2.1B kopecks (~21M RUB) — fine per-row today but creates a
-- type-inconsistency trap because repository SUM aggregates already return BIGINT.
-- Mixing Int and Long in service code keeps producing `.toLong()` boilerplate and
-- easy-to-miss overflow risks once cumulative volumes grow (platform fees, payouts,
-- earnings across periods). Aligning storage and Kotlin types on Long removes the trap.
--
-- Tables/columns affected:
--   payments: amount_kopecks, platform_fee_kopecks, master_payout_kopecks,
--             deposit_amount_kopecks, captured_amount_kopecks
--   refunds:  amount_kopecks, requested_amount_kopecks
--
-- ALTER ... TYPE BIGINT requires a full table rewrite under AccessExclusive lock.
-- Acceptable today (small payments table). For large prod volume this would need
-- a multi-step copy-and-swap migration; flag if rerun against a heavy database.

ALTER TABLE public.payments
    ALTER COLUMN amount_kopecks TYPE BIGINT,
    ALTER COLUMN platform_fee_kopecks TYPE BIGINT,
    ALTER COLUMN master_payout_kopecks TYPE BIGINT,
    ALTER COLUMN deposit_amount_kopecks TYPE BIGINT,
    ALTER COLUMN captured_amount_kopecks TYPE BIGINT;

ALTER TABLE public.refunds
    ALTER COLUMN amount_kopecks TYPE BIGINT,
    ALTER COLUMN requested_amount_kopecks TYPE BIGINT;
