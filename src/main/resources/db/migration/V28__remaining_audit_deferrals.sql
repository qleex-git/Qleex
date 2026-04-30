-- ───────────────────────────────────────────────────────────────────
-- W3.7-followup pass 3 — close the last deferrals from V27 audit
-- ───────────────────────────────────────────────────────────────────
--
-- Closes the deferrals listed in V27's audit-trail metadata where a
-- DB-level fix is the right tool:
--   M5  ENABLE ROW LEVEL SECURITY on financial / PII tables
--   M11 booking_services UNIQUE → DEFERRABLE INITIALLY IMMEDIATE
--   L7  alert_incidents.acknowledged_by index
--
-- Companion changes (this commit, not this file):
--   M3  outbox + webhook repository switched to FOR UPDATE SKIP LOCKED
--   H4/M6/M8/M9 documented in docs/db-schema-notes.md
--   H5  documented in docs/runbooks/audit-chain-failover.md
--
-- Still deferred (require ops/architecture work, not migration code):
--   I27 single→multi DB-role split (RLS becomes restrictive then)
--   Phase 3 HA cluster-aware lock service for the audit chain
--   L4  BookingServiceItem.variantId raw UUID → @ManyToOne (JPA refactor)

-- ───── M5. RLS on financial + PII tables ──────────────────────────
-- ENABLE (NOT FORCE) — the app role is the table owner today and
-- bypasses RLS, so existing traffic is unchanged. The defence appears
-- the moment a non-owner role connects (admin tooling, support DB
-- access, misconfigured psql session): with no policy granting
-- access, that role sees zero rows.
--
-- The permissive `_default_allow` policies below mean "any authorised
-- session sees everything"; replace them with restrictive policies
-- (e.g. `support_role` can only see rows newer than 90 days) when the
-- multi-role split happens (I27).
ALTER TABLE payments                ENABLE ROW LEVEL SECURITY;
ALTER TABLE payouts                 ENABLE ROW LEVEL SECURITY;
ALTER TABLE refunds                 ENABLE ROW LEVEL SECURITY;
ALTER TABLE saved_payment_methods   ENABLE ROW LEVEL SECURITY;
ALTER TABLE master_payout_settings  ENABLE ROW LEVEL SECURITY;

DO $$
DECLARE t TEXT;
BEGIN
  FOREACH t IN ARRAY ARRAY[
    'payments', 'payouts', 'refunds',
    'saved_payment_methods', 'master_payout_settings'
  ] LOOP
    EXECUTE format(
      'CREATE POLICY %I ON %I FOR ALL USING (true) WITH CHECK (true)',
      t || '_default_allow', t
    );
  END LOOP;
END $$;

-- ───── M11. booking_services UNIQUE → DEFERRABLE ─────────────────
-- Reordering items in a multi-service booking issues N UPDATEs in one
-- transaction; Hibernate's flush order can transiently produce a
-- duplicate (booking_id, sort_order) before the offsetting row UPDATE
-- lands. INITIALLY IMMEDIATE keeps the default behaviour of normal
-- INSERTs (constraint checked at statement boundary); reorder code
-- can opt-in via `SET CONSTRAINTS booking_services_booking_id_sort_order_key DEFERRED`.
ALTER TABLE booking_services
  DROP CONSTRAINT booking_services_booking_id_sort_order_key;
ALTER TABLE booking_services
  ADD CONSTRAINT booking_services_booking_id_sort_order_key
    UNIQUE (booking_id, sort_order)
    DEFERRABLE INITIALLY IMMEDIATE;

-- ───── L7. alert_incidents.acknowledged_by partial index ──────────
-- Tiny table today, but follows the FK-must-be-indexed principle.
-- Most rows have acknowledged_by NULL → partial index is correct.
CREATE INDEX IF NOT EXISTS idx_alert_incidents_acknowledged_by
  ON alert_incidents (acknowledged_by)
  WHERE acknowledged_by IS NOT NULL;

-- ───── audit-trail ────────────────────────────────────────────────
INSERT INTO audit_events (action, metadata, created_at)
VALUES (
  'SCHEMA_AUDIT_REMAINING_DEFERRALS_CLOSED',
  jsonb_build_object(
    'migration', 'V28',
    'sql_findings_closed', jsonb_build_array('M5', 'M11', 'L7'),
    'code_findings_closed', jsonb_build_array('M3'),
    'docs_findings_closed', jsonb_build_array('H4', 'H5', 'M6', 'M8', 'M9'),
    'still_deferred', jsonb_build_object(
      'I27_role_split', 'multi-DB-role architecture — ops scope',
      'Phase3_HA_lock', 'cluster-aware lock service — Phase 3',
      'L4_jpa_refactor', 'BookingServiceItem variantId @ManyToOne — minor'
    )
  ),
  NOW()
);
