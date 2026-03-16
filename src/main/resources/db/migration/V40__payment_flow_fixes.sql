-- V40: Payment flow fixes
-- FIX-05: Persistent idempotency keys for capture/cancel (prevents double execution on retry)
-- FIX-09: Track actually captured amount (may differ from authorized amount on partial capture)

ALTER TABLE payments ADD COLUMN IF NOT EXISTS capture_idempotency_key UUID;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS cancel_idempotency_key UUID;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS captured_amount_kopecks INT;
