-- V47 — #11 Складской учёт Инкр.2: per-booking material-consumption ledger (COGS snapshot).
-- On BookingCompleted, the deduction handler writes one row per (booking, service) with the material
-- cost SNAPSHOTTED at completion (never recomputed from current BOM — editing a BOM later must not
-- rewrite history; mirrors bookings.service_price_snapshot_kopecks). Analytics (Инкр.3) sums these.
-- Net-new, additive; applies clean on the not-yet-bootstrapped prod (empty tables).

CREATE TABLE public.material_consumptions (
    id                    uuid DEFAULT gen_random_uuid() NOT NULL,
    booking_id            uuid,        -- nullable: 152-ФЗ erasure nulls it (ON DELETE SET NULL)
    master_id             uuid NOT NULL,
    service_id            uuid,        -- nullable: service may be deleted (ON DELETE SET NULL)
    material_cost_kopecks bigint NOT NULL,
    consumed_at           timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT material_consumptions_pkey PRIMARY KEY (id),
    CONSTRAINT material_consumptions_cost_check CHECK (material_cost_kopecks >= 0),
    -- Idempotency backstop: one consumption per (booking, service line). The handler also checks
    -- existsByBookingId up front, so a replayed BookingCompleted event never double-deducts.
    CONSTRAINT uq_material_consumptions_booking_service UNIQUE (booking_id, service_id),
    CONSTRAINT material_consumptions_booking_fk FOREIGN KEY (booking_id)
        REFERENCES public.bookings(id) ON DELETE SET NULL,
    CONSTRAINT material_consumptions_master_fk FOREIGN KEY (master_id)
        REFERENCES public.master_profiles(id) ON DELETE CASCADE,
    CONSTRAINT material_consumptions_service_fk FOREIGN KEY (service_id)
        REFERENCES public.master_services(id) ON DELETE SET NULL
);
-- master_id+consumed_at serves the analytics period query; service_id serves the per-service rollup
-- + its FK cascade. booking_id is served by the prefix of uq_material_consumptions_booking_service.
CREATE INDEX idx_material_consumptions_master_consumed ON public.material_consumptions (master_id, consumed_at);
CREATE INDEX idx_material_consumptions_service ON public.material_consumptions (service_id);
