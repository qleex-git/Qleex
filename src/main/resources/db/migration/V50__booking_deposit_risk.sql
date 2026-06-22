-- Feature #1 «Депозит по риску» — per-booking deposit DECISION (deterministic risk engine).
--
-- All nullable: only populated when app.deposit.risk.enabled is on at booking-create time. The actual
-- charged % stays in the existing `deposit_percent_snapshot`; these columns capture the risk BASIS for
-- audit + idempotency (stable per booking) + the master-facing CRM reliability signal.
--
-- Nullable columns with no default → metadata-only ADD COLUMN (no table rewrite/long lock). No index
-- needed: the engine reads existing baseline partial indexes (no_show_at / late_cancel / master+client).
ALTER TABLE public.bookings ADD COLUMN risk_level text;
ALTER TABLE public.bookings ADD COLUMN deposit_required boolean;
ALTER TABLE public.bookings ADD COLUMN recommended_deposit_percent integer;

ALTER TABLE public.bookings ADD CONSTRAINT chk_booking_risk_level
    CHECK (risk_level IS NULL OR risk_level IN ('LOW', 'MEDIUM', 'HIGH'));
ALTER TABLE public.bookings ADD CONSTRAINT chk_booking_recommended_deposit_percent
    CHECK (recommended_deposit_percent IS NULL OR (recommended_deposit_percent >= 0 AND recommended_deposit_percent <= 100));
