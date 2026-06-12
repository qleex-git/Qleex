-- V12 — booking channel attribution (2026-06).
--
-- Adds bookings.source for channel-mix analytics (where bookings originate). Additive,
-- backfills existing rows to DIRECT (the safe default). Enum-as-TEXT + CHECK per convention;
-- @Enumerated(STRING) on Booking.source. No FK. Plain CREATE INDEX (prod bookings small /
-- not bootstrapped; CONCURRENTLY would break in-txn Flyway).

ALTER TABLE bookings
    ADD COLUMN source text NOT NULL DEFAULT 'DIRECT';

ALTER TABLE bookings
    ADD CONSTRAINT chk_booking_source
    CHECK (source = ANY (ARRAY['DIRECT','SEARCH','FAVORITE','REBOOK','GIFT_CARD','RECURRING']));

-- Backs the bookings-by-source breakdown aggregation.
CREATE INDEX idx_bookings_source ON bookings (source);
