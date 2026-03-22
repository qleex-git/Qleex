-- T4-1: Quick Fields — service description/sort/autoConfirm, master socials/advance/response/activity, booking clientRequest/number

-- 1) master_services: description, sort_order, auto_confirm
ALTER TABLE master_services ADD COLUMN description VARCHAR(500);
ALTER TABLE master_services ADD COLUMN sort_order INT NOT NULL DEFAULT 0;
ALTER TABLE master_services ADD COLUMN auto_confirm BOOLEAN NOT NULL DEFAULT false;

-- Backfill sort_order deterministically (tie-break on id)
UPDATE master_services ms SET sort_order = sub.rn FROM (
    SELECT id, (ROW_NUMBER() OVER (PARTITION BY master_id ORDER BY created_at, id) - 1)::INT AS rn
    FROM master_services
) sub WHERE ms.id = sub.id;

-- 2) master_profiles: socials, advance booking, response tracking, last active
ALTER TABLE master_profiles ADD COLUMN social_instagram VARCHAR(100);
ALTER TABLE master_profiles ADD COLUMN social_tiktok VARCHAR(100);
ALTER TABLE master_profiles ADD COLUMN min_advance_minutes INT NOT NULL DEFAULT 120
    CHECK (min_advance_minutes >= 0 AND min_advance_minutes <= 10080);
ALTER TABLE master_profiles ADD COLUMN max_advance_days INT NOT NULL DEFAULT 90
    CHECK (max_advance_days >= 1 AND max_advance_days <= 365);
ALTER TABLE master_profiles ADD COLUMN avg_response_minutes DOUBLE PRECISION;
ALTER TABLE master_profiles ADD COLUMN confirm_count INT NOT NULL DEFAULT 0;
ALTER TABLE master_profiles ADD COLUMN last_active_at TIMESTAMPTZ;

-- 3) bookings: client_request, booking_number
ALTER TABLE bookings ADD COLUMN client_request VARCHAR(500);

CREATE SEQUENCE booking_number_seq START WITH 1 INCREMENT BY 1;
ALTER TABLE bookings ADD COLUMN booking_number BIGINT;

-- Deterministic backfill (tie-break on id)
UPDATE bookings b SET booking_number = sub.num FROM (
    SELECT id, nextval('booking_number_seq') AS num
    FROM bookings ORDER BY created_at, id
) sub WHERE b.id = sub.id;

-- Realign sequence to max after backfill
SELECT setval('booking_number_seq', COALESCE((SELECT MAX(booking_number) FROM bookings), 0));

ALTER TABLE bookings ALTER COLUMN booking_number SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN booking_number SET DEFAULT nextval('booking_number_seq');
ALTER TABLE bookings ADD CONSTRAINT uq_booking_number UNIQUE (booking_number);
