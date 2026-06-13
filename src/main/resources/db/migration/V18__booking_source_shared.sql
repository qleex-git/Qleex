-- V18 — add SHARED to bookings.source (2026-06).
--
-- Attribution for bookings that came from a link the master shared themselves
-- (`/m/{slug}?source=shared`) — the share-loop growth metric. Additive: re-create the
-- CHECK with the extra value (existing rows already satisfy the old set).

ALTER TABLE bookings DROP CONSTRAINT chk_booking_source;

ALTER TABLE bookings
    ADD CONSTRAINT chk_booking_source
    CHECK (source = ANY (ARRAY['DIRECT', 'SEARCH', 'FAVORITE', 'REBOOK', 'GIFT_CARD', 'RECURRING', 'SALON', 'SHARED']));
