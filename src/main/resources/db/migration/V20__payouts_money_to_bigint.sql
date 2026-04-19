-- Widen payout money columns from INT to BIGINT to match payment entity promotion.
-- Safe: BIGINT is a superset of INT; no data loss, no lock escalation on Postgres 18.
ALTER TABLE payouts ALTER COLUMN gross_amount_kopecks TYPE BIGINT;
ALTER TABLE payouts ALTER COLUMN platform_fee_kopecks TYPE BIGINT;
ALTER TABLE payouts ALTER COLUMN net_amount_kopecks TYPE BIGINT;
