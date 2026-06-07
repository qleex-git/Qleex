-- Telegram phone-binding: records WHEN the user proved (via the Telegram "share
-- phone" button) that their Telegram-verified phone matches — or, on first contact
-- through the bot, became — the account's main phone identity. NULL = not verified.
-- Additive, nullable; no backfill.

ALTER TABLE users ADD COLUMN telegram_phone_verified_at TIMESTAMPTZ;
