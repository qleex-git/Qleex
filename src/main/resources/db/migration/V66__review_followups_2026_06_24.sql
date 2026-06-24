-- V66 — code-review follow-ups (2026-06-24): inventory inbox CHECK fix (CRITICAL) + FK/constraint
-- hardening surfaced by the 100-commit review.
--
-- All blocks are additive and safe on the not-yet-bootstrapped prod (every affected feature table is
-- empty / behind a default-OFF flag). Each block is independent; Flyway runs the whole file in one
-- transaction, so a failure in any block rolls back the rest.

-- 1. CRITICAL — inbox_notifications.type CHECK is missing 'LOW_STOCK'.
--    LowStockNotifier.notifyIfCrossed writes type=LOW_STOCK *synchronously* inside the stock-deduction
--    (InventoryDeductionService) and manual adjust/receive (InventoryService) transactions. The first
--    threshold crossing after app.inventory.enabled=true throws DataIntegrityViolationException and rolls
--    the whole movement back — inventory silently breaks exactly when stock runs low. V40 synced the
--    other live enum values but predated the inventory feature, so LOW_STOCK was never added.
--    ADDITIVE: the new ARRAY is a strict superset of V40's, so ADD CONSTRAINT cannot fail on any row.
ALTER TABLE inbox_notifications DROP CONSTRAINT inbox_notifications_type_check;
ALTER TABLE inbox_notifications
    ADD CONSTRAINT inbox_notifications_type_check
    CHECK (type = ANY (ARRAY[
        -- existing values (kept verbatim from V40 — strict superset)
        'BOOKING_CREATED', 'BOOKING_CONFIRMED', 'BOOKING_CANCELLED', 'BOOKING_COMPLETED',
        'BOOKING_NO_SHOW', 'BOOKING_REMINDER_24H', 'BOOKING_REMINDER_1H', 'BOOKING_RESCHEDULED',
        'REVIEW_RECEIVED', 'REVIEW_REPLY', 'TIP_RECEIVED', 'TICKET_STATUS_CHANGED', 'TICKET_REPLY',
        'SYSTEM', 'BOOKING_CLIENT_ARRIVED', 'AUTO_COMPLETED', 'AUTO_NO_SHOW', 'REMINDER_24H',
        'REMINDER_1H', 'REVIEW_CREATED', 'TICKET_REPLY_ADDED', 'TICKET_RESOLVED', 'TICKET_REOPENED',
        'CHAT_MESSAGE', 'WAITLIST_AVAILABLE', 'REBOOK_REMINDER', 'REVIEW_REQUEST',
        -- V66: the inventory low-stock alert value that LowStockNotifier writes
        'LOW_STOCK'
    ]));

-- 2. HIGH — retail_sales.client_id had no FK and no index (every other FK in the schema is indexed and
--    backed by a constraint). Add the FK (ON DELETE SET NULL — keep the sale row, drop only the client
--    link, on 152-ФЗ erasure) + a partial index so per-client sales lookups don't seq-scan.
ALTER TABLE retail_sales
    ADD CONSTRAINT retail_sales_client_fk FOREIGN KEY (client_id)
        REFERENCES users (id) ON DELETE SET NULL;
CREATE INDEX idx_retail_sales_client ON retail_sales (client_id) WHERE client_id IS NOT NULL;

-- 3. HIGH — material_consumptions UNIQUE(booking_id, service_id) treats NULL booking_id as distinct, so
--    once a 152-ФЗ erasure nulls booking_id the constraint stops deduping. The one-COGS-row-per-(booking,
--    service) contract only matters while the booking is live, so make it a PARTIAL unique index over
--    live rows. Behaviour for non-null bookings is identical to the old constraint.
ALTER TABLE material_consumptions DROP CONSTRAINT uq_material_consumptions_booking_service;
CREATE UNIQUE INDEX uq_material_consumptions_booking_service
    ON material_consumptions (booking_id, service_id) WHERE booking_id IS NOT NULL;

-- 4. MEDIUM — payroll_statements money/count columns lacked non-negative CHECKs (salon_master_payroll
--    has them; the immutable statement table didn't). Snapshot-integrity backstop.
ALTER TABLE payroll_statements
    ADD CONSTRAINT chk_payroll_stmt_nonneg
        CHECK (service_revenue_kopecks >= 0 AND earned_kopecks >= 0 AND completed_bookings >= 0);

-- 5. MEDIUM — users.stub_phone_e164 had no length bound. Stub phones are normalised RU E.164 (≤16 chars);
--    cap at 20 as a cheap anti-garbage guard, matching the baseline's bounded-text convention.
ALTER TABLE users
    ADD CONSTRAINT users_stub_phone_e164_len
        CHECK (stub_phone_e164 IS NULL OR char_length(stub_phone_e164) <= 20);

-- 6. MEDIUM — concurrent walk-ins for the same (master, phone) can create two STUB users (no DB guard),
--    permanently splitting that client's CRM history. Add a partial UNIQUE matching the exact lookup in
--    UserRepository.findFirstByCreatedByMasterIdAndStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull:
--    only active (non-tombstoned) phone-bearing STUBs. Name-only stubs (phone NULL) and REGISTERED rows
--    are excluded, so no baseline/seed row is affected.
CREATE UNIQUE INDEX uq_users_stub_phone_per_master
    ON users (created_by_master_id, stub_phone_e164)
    WHERE contact_kind = 'STUB' AND stub_phone_e164 IS NOT NULL AND merged_into_user_id IS NULL;
