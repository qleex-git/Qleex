-- V39: Payment Flow v2 — full platform payment support
-- Two-stage payments, CLIENT_ARRIVED status, price snapshots, scheduler fields

-- 1. BookingStatus: + CLIENT_ARRIVED
ALTER TABLE bookings DROP CONSTRAINT IF EXISTS bookings_status_check;
ALTER TABLE bookings ADD CONSTRAINT bookings_status_check
  CHECK (status IN ('PENDING','CONFIRMED','CANCELLED','COMPLETED','NO_SHOW','CLIENT_ARRIVED'));

-- 2. Price snapshot on bookings (protects against service price changes after booking)
ALTER TABLE bookings ADD COLUMN service_price_snapshot_kopecks INT;
ALTER TABLE bookings ADD COLUMN deposit_percent_snapshot INT;
-- Backfill from service FK (one-time)
UPDATE bookings b SET
  service_price_snapshot_kopecks = s.price_kopecks,
  deposit_percent_snapshot = 20
FROM master_services s WHERE b.service_id = s.id AND b.service_price_snapshot_kopecks IS NULL;
ALTER TABLE bookings ALTER COLUMN service_price_snapshot_kopecks SET NOT NULL;
ALTER TABLE bookings ALTER COLUMN deposit_percent_snapshot SET NOT NULL;

-- 3. Payment mode on bookings
ALTER TABLE bookings ADD COLUMN payment_mode TEXT NOT NULL DEFAULT 'DEPOSIT_PLUS_CASH';
ALTER TABLE bookings ADD CONSTRAINT bookings_payment_mode_check
  CHECK (payment_mode IN ('FULL_CARD','DEPOSIT_PLUS_CASH'));

-- 4. Scheduler idempotency fields
ALTER TABLE bookings ADD COLUMN arrived_reminder_sent_at TIMESTAMPTZ;
ALTER TABLE bookings ADD COLUMN complete_reminder_sent_at TIMESTAMPTZ;
ALTER TABLE bookings ADD COLUMN auto_completed_at TIMESTAMPTZ;

-- 5. Payment capture/deposit tracking + hold expiry
ALTER TABLE payments ADD COLUMN capture_mode TEXT;
ALTER TABLE payments ADD CONSTRAINT payments_capture_mode_check
  CHECK (capture_mode IN ('IMMEDIATE','TWO_STAGE') OR capture_mode IS NULL);
ALTER TABLE payments ADD COLUMN deposit_amount_kopecks INT;
ALTER TABLE payments ADD COLUMN hold_expires_at TIMESTAMPTZ;

-- 6. Indexes for scheduler queries
CREATE INDEX idx_bookings_status_confirmed_starts ON bookings(status, starts_at)
  WHERE status = 'CONFIRMED';
CREATE INDEX idx_bookings_status_client_arrived_ends ON bookings(status, ends_at)
  WHERE status = 'CLIENT_ARRIVED';
CREATE INDEX idx_payments_status_authorized_hold ON payments(status, hold_expires_at)
  WHERE status = 'AUTHORIZED';

-- 7. Notification type for CLIENT_ARRIVED
ALTER TABLE inbox_notifications DROP CONSTRAINT IF EXISTS inbox_notifications_type_check;
ALTER TABLE inbox_notifications ADD CONSTRAINT inbox_notifications_type_check
  CHECK (type IN (
    'BOOKING_CREATED','BOOKING_CONFIRMED','BOOKING_CANCELLED',
    'BOOKING_COMPLETED','BOOKING_NO_SHOW','BOOKING_REMINDER_24H',
    'BOOKING_REMINDER_1H','BOOKING_RESCHEDULED','REVIEW_RECEIVED',
    'REVIEW_REPLY','TIP_RECEIVED','TICKET_STATUS_CHANGED',
    'TICKET_REPLY','SYSTEM','BOOKING_CLIENT_ARRIVED'
  ));
