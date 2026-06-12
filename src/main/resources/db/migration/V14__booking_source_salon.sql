-- V14 — add SALON to bookings.source (2026-06).
--
-- Salon quick-add bookings were falling through to DIRECT; SALON makes the attribution
-- breakdown correct. Additive: re-create the CHECK with the extra value (existing rows
-- already satisfy the old set, so the new constraint validates cleanly).

ALTER TABLE bookings DROP CONSTRAINT chk_booking_source;

ALTER TABLE bookings
    ADD CONSTRAINT chk_booking_source
    CHECK (source = ANY (ARRAY['DIRECT','SEARCH','FAVORITE','REBOOK','GIFT_CARD','RECURRING','SALON']));
