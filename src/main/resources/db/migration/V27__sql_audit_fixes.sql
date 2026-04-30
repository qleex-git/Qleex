-- ───────────────────────────────────────────────────────────────────
-- W3.7-followup — SQL audit fixes (DB-reviewer 2 passes, 2026-04-30)
-- ───────────────────────────────────────────────────────────────────
--
-- Closes 16 findings across two audit passes:
--   Pass 1 (7 fixes):
--     C1  canonical_audit_payload NULL-safety on p_prev_hash
--     C2  salon_master_time_blocks missing EXCLUDE GIST
--     H1  bookings.arrived_at unindexed for CLIENT_ARRIVED queries
--     H2  bookings.gift_card_amount_kopecks nullable but JPA-mapped non-null
--     M1  bookings.variant_id FK column unindexed
--     M2  booking_intents (master_id, status) unindexed for dashboard
--     M4  booking_services.variant_id has no FK to service_variants
--   Pass 2 (9 more):
--     C3  EXCLUDE on salon_master_time_blocks needs pre-clean (dirty-data crash)
--     C4  booking_number_seq not OWNED BY → orphan-on-drop
--     H6  notification_deliveries.outbox_event_id missing FK to outbox_events
--     H7  gift_card_usages.booking_id FK unindexed
--     H8  booking_intents.service_id + .converted_booking_id FKs unindexed
--     H9  client_packages.payment_id FK unindexed
--     H10 trusted_devices.user_id no general index (partial only)
--     H11 card_binding_intents.user_id no index
--     M7  salon_services missing price_kopecks/duration_minutes CHECK
--     M10 salon_master_services.sort_order no CHECK >= 0

-- ───── C1. canonical_audit_payload NULL-safe on prev_hash ─────────
-- Defensive against a future maintenance script that forgets the
-- genesis guard. Existing callers always pass non-null prev_hash, so
-- recomputing every existing row's hash post-migration is bit-exact
-- identical. No data change.
CREATE OR REPLACE FUNCTION canonical_audit_payload(
  p_id UUID,
  p_created_at TIMESTAMPTZ,
  p_actor_id UUID,
  p_action TEXT,
  p_metadata JSONB,
  p_prev_hash TEXT
) RETURNS TEXT AS $$
  SELECT
    COALESCE(p_id::text, '') ||
    COALESCE(to_char(p_created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'), '') ||
    COALESCE(p_actor_id::text, '') ||
    COALESCE(p_action, '') ||
    COALESCE(p_metadata::text, '') ||
    COALESCE(p_prev_hash, '');
$$ LANGUAGE sql IMMUTABLE;

-- ───── C2 + C3. salon_master_time_blocks EXCLUDE + dedup ──────────
-- master_time_blocks (V1) has this constraint; the salon-master mirror
-- (V7) shipped without it. Two concurrent INSERTs of overlapping time
-- blocks for the same salon_master_id were not rejected at the DB
-- layer — the slot algorithm treats both as authoritative and corrupts
-- availability.
--
-- C3: ADD CONSTRAINT EXCLUDE GIST runs a full table scan and ABORTS
-- the migration on existing overlapping data. V7 has been live (in
-- staging) for unknown duration, so dirty data is possible. Dedup
-- first — keep the row with the smallest `id` (UUID sort, arbitrary
-- but deterministic) and drop the rest.
DELETE FROM salon_master_time_blocks a
  USING salon_master_time_blocks b
  WHERE a.salon_master_id = b.salon_master_id
    AND tstzrange(a.starts_at, a.ends_at, '[)') && tstzrange(b.starts_at, b.ends_at, '[)')
    AND a.id > b.id;

ALTER TABLE salon_master_time_blocks
  ADD CONSTRAINT no_sm_time_block_overlap
  EXCLUDE USING gist (
    salon_master_id WITH =,
    tstzrange(starts_at, ends_at, '[)') WITH &&
  );

-- ───── C4. booking_number_seq OWNED BY ────────────────────────────
-- Free-standing sequence is silently orphaned if `bookings.booking_number`
-- is dropped or renamed. ALTER OWNED BY makes the sequence a dependent
-- object; pg_dump emits it inline with the table; DROP COLUMN drops it
-- automatically.
ALTER SEQUENCE booking_number_seq OWNED BY bookings.booking_number;

-- ───── H1. Index on arrived_at for CLIENT_ARRIVED lifecycle ───────
CREATE INDEX IF NOT EXISTS idx_bookings_arrived_at
  ON bookings (arrived_at)
  WHERE status = 'CLIENT_ARRIVED';

-- ───── H2. gift_card_amount_kopecks NOT NULL ──────────────────────
UPDATE bookings SET gift_card_amount_kopecks = 0
  WHERE gift_card_amount_kopecks IS NULL;
ALTER TABLE bookings
  ALTER COLUMN gift_card_amount_kopecks SET NOT NULL;

-- ───── H6. notification_deliveries → outbox_events FK + index ─────
-- Without the FK a delivery row can outlive its outbox_event, leaving
-- the worker's JOIN-back to fetch payload returning empty — silent
-- "processed but never sent" ghosts. ON DELETE CASCADE matches the
-- intended lifecycle (outbox_event is the parent).
ALTER TABLE notification_deliveries
  ADD CONSTRAINT notification_deliveries_outbox_event_id_fkey
  FOREIGN KEY (outbox_event_id) REFERENCES outbox_events(id)
  ON DELETE CASCADE
  NOT VALID;
ALTER TABLE notification_deliveries
  VALIDATE CONSTRAINT notification_deliveries_outbox_event_id_fkey;

CREATE INDEX IF NOT EXISTS idx_notification_deliveries_outbox_event
  ON notification_deliveries (outbox_event_id);

-- ───── H7. gift_card_usages.booking_id index ──────────────────────
CREATE INDEX IF NOT EXISTS idx_gift_card_usages_booking
  ON gift_card_usages (booking_id);

-- ───── H8. booking_intents service_id + converted_booking_id ──────
CREATE INDEX IF NOT EXISTS idx_booking_intents_service_id
  ON booking_intents (service_id)
  WHERE service_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_booking_intents_converted_booking
  ON booking_intents (converted_booking_id)
  WHERE converted_booking_id IS NOT NULL;

-- ───── H9. client_packages.payment_id ─────────────────────────────
CREATE INDEX IF NOT EXISTS idx_client_packages_payment_id
  ON client_packages (payment_id)
  WHERE payment_id IS NOT NULL;

-- ───── H10. trusted_devices.user_id general index ─────────────────
-- The existing idx_td_user_trusted is partial (only TRUSTED rows).
-- "list ALL devices for user X" (account management page) needs a
-- non-partial index.
CREATE INDEX IF NOT EXISTS idx_trusted_devices_user_id
  ON trusted_devices (user_id);

-- ───── H11. card_binding_intents.user_id ──────────────────────────
CREATE INDEX IF NOT EXISTS idx_card_binding_intents_user_id
  ON card_binding_intents (user_id);

-- ───── M1. Index bookings.variant_id ──────────────────────────────
CREATE INDEX IF NOT EXISTS idx_bookings_variant_id
  ON bookings (variant_id)
  WHERE variant_id IS NOT NULL;

-- ───── M2. Index booking_intents (master_id, status) ──────────────
CREATE INDEX IF NOT EXISTS idx_booking_intents_master
  ON booking_intents (master_id, created_at DESC)
  WHERE status IN ('ACTIVE', 'NOTIFIED');

-- ───── M4. booking_services.variant_id FK ─────────────────────────
ALTER TABLE booking_services
  ADD CONSTRAINT booking_services_variant_id_fkey
  FOREIGN KEY (variant_id) REFERENCES service_variants(id)
  ON DELETE SET NULL
  NOT VALID;
ALTER TABLE booking_services
  VALIDATE CONSTRAINT booking_services_variant_id_fkey;

-- ───── M7. salon_services domain CHECKs ───────────────────────────
-- Mirror master_services CHECKs that V12 forgot to copy.
ALTER TABLE salon_services
  ADD CONSTRAINT salon_services_price_kopecks_check
  CHECK (price_kopecks >= 0);
ALTER TABLE salon_services
  ADD CONSTRAINT salon_services_duration_minutes_check
  CHECK (duration_minutes > 0);

-- ───── M10. salon_master_services.sort_order CHECK ────────────────
ALTER TABLE salon_master_services
  ADD CONSTRAINT salon_master_services_sort_order_check
  CHECK (sort_order >= 0);

-- ───── 8. Audit-trail entry ───────────────────────────────────────
INSERT INTO audit_events (action, metadata, created_at)
VALUES (
  'SCHEMA_AUDIT_FIXES_APPLIED',
  jsonb_build_object(
    'migration', 'V27',
    'pass1_findings_closed',
      jsonb_build_array('C1', 'C2', 'H1', 'H2', 'M1', 'M2', 'M4'),
    'pass2_findings_closed',
      jsonb_build_array('C3', 'C4', 'H6', 'H7', 'H8', 'H9', 'H10', 'H11', 'M7', 'M10'),
    'findings_deferred',
      jsonb_build_object(
        'H3',
          'salon_master_id race — fixed in BookingService.kt code, not SQL',
        'H4',
          'V1 squash baseline still shows INTEGER for money — DR/staging trap; needs comment block in V1',
        'H5',
          'V26 IDENTITY across cluster failover — needs cluster-aware lock service (Phase 3 HA)',
        'M3',
          'outbox/webhook need application-side SKIP LOCKED — design-level',
        'M5',
          'payments/saved_payment_methods/payouts no RLS — ops/I27 scope',
        'M6',
          'V26 DESC unique index — documentation only',
        'M8/M9',
          'V15/V16 TIMESTAMP→TIMESTAMPTZ already fixed in V23; V1 squash drift',
        'M11',
          'booking_services UNIQUE non-DEFERRABLE — defer until BookingLifecycleCommandService is reviewed',
        'L4',
          'BookingServiceItem.variant_id raw UUID vs @ManyToOne — minor inconsistency',
        'L7',
          'alert_incidents.acknowledged_by FK unindexed — small table'
      )
  ),
  NOW()
);
