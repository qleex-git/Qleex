-- Audit-2026-05-09 Phase 2: missing indexes for FK / hot-path lookups.
--
-- Background. Audit findings F4 (notification_deliveries.provider_message_id),
-- F5 (payments FKs), F6 (users.name CRM search) plus a list of FK-without-index
-- on smaller tables. All identified as seq-scan hot paths or cascade-DELETE
-- amplifiers (catalog: ~/Documents/qleex-mac-bundle/AUDIT-2026-05-09.md → "Hot
-- indexes missing" / "Quick wins").
--
-- Lock posture. Following the V32 / V26 convention: pre-launch tables are
-- small and the AccessExclusiveLock held by a regular CREATE INDEX is bounded
-- (sub-second on tables under 100k rows). Once a covered table grows past
-- ~5M rows post-launch, recreate the index with CREATE INDEX CONCURRENTLY in
-- a separate `--no-transaction` migration (or via DBA console) to avoid
-- blocking writers.
--
-- Idempotency. Every statement uses IF NOT EXISTS so re-running on a stand
-- with partial application is safe.

-- ── F4 — notification_deliveries.provider_message_id ─────────────────────
-- PostboxWebhookEventDispatcher.findFirstByProviderMessageId is the dispatch
-- path for every Bounce / Delivery / Open / Click event from Yandex Postbox.
-- Without this index that lookup is a full sequential scan over the entire
-- delivery log. Partial: provider_message_id is NULL for in-flight rows, so
-- we only index the persisted external IDs.
CREATE INDEX IF NOT EXISTS idx_notification_deliveries_provider_message_id
  ON notification_deliveries (provider_message_id)
  WHERE provider_message_id IS NOT NULL;

-- ── F5 — payments FKs without index ──────────────────────────────────────
-- saved_payment_method_id: cascade DELETE of a SavedPaymentMethod (rare but
-- exercised when a user removes a card) currently scans payments end-to-end
-- because the FK has no supporting index. Same pattern for the
-- reconfirmation_intent_id back-reference. Partial: most payments have NULL
-- in both, so the index footprint stays small.
CREATE INDEX IF NOT EXISTS idx_payments_saved_payment_method_id
  ON payments (saved_payment_method_id)
  WHERE saved_payment_method_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_payments_reconfirmation_intent_id
  ON payments (reconfirmation_intent_id)
  WHERE reconfirmation_intent_id IS NOT NULL;

-- ── F6 — users.name trigram (CRM client search) ──────────────────────────
-- BookingRepository.findDistinctClients{ByMaster,BySalonMasters}AndName
-- runs `LOWER(b.client.name) LIKE '%q%'` — without a trigram index this is a
-- sequential scan on users joined from bookings on every CRM query. pg_trgm
-- is already installed in V1, so a GIN(gin_trgm_ops) index is the canonical
-- fix.
CREATE INDEX IF NOT EXISTS idx_users_name_trgm
  ON users USING gin (name gin_trgm_ops);

-- ── Additional FK gaps (no specific F-id, listed in audit "Hot indexes
-- missing" addendum) ─────────────────────────────────────────────────────
-- gift_cards: redemption flow joins on master_id and redeemed_by; existing
-- idx_gift_cards_purchaser only covers the purchaser side.
CREATE INDEX IF NOT EXISTS idx_gift_cards_master_id
  ON gift_cards (master_id) WHERE master_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_gift_cards_redeemed_by
  ON gift_cards (redeemed_by) WHERE redeemed_by IS NOT NULL;

-- reviews.moderated_by: admin moderation queue queries scan reviews to
-- attribute decisions back to moderators.
CREATE INDEX IF NOT EXISTS idx_reviews_moderated_by
  ON reviews (moderated_by) WHERE moderated_by IS NOT NULL;

-- client_packages.service_id: when a client uses a package on a booking,
-- the service-eligibility check looks up packages by (master_id, service_id).
-- master_id is already indexed (idx_client_packages_master); service_id is
-- the missing half of the composite-friendly access pattern.
CREATE INDEX IF NOT EXISTS idx_client_packages_service_id
  ON client_packages (service_id) WHERE service_id IS NOT NULL;

-- booking_intents.variant_id: variant-aware availability lookups join
-- booking_intents on (master_id, variant_id, starts_at). Without this index,
-- variant-only queries fall back to the master-time composite + filter.
CREATE INDEX IF NOT EXISTS idx_booking_intents_variant_id
  ON booking_intents (variant_id) WHERE variant_id IS NOT NULL;
