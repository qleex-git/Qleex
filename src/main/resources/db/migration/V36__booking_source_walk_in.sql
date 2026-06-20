-- V36 — add WALK_IN to bookings.source (2026-06).
--
-- A master logs a walk-in client (physically present, no online booking) via the
-- solo quick-add UI. Attribution channel for those bookings. Additive: re-create the
-- CHECK with the extra value (existing rows already satisfy the old set). Mirrors V18.

ALTER TABLE bookings DROP CONSTRAINT chk_booking_source;

ALTER TABLE bookings
    ADD CONSTRAINT chk_booking_source
    CHECK (source = ANY (ARRAY['DIRECT', 'SEARCH', 'FAVORITE', 'REBOOK', 'GIFT_CARD', 'RECURRING', 'SALON', 'SHARED', 'WALK_IN']));
