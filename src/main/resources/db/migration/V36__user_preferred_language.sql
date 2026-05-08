-- I52 Postbox: per-user preferred language for email + push + SMS rendering.
-- Default 'RU' (primary market). EN supported; future locales extend this CHECK constraint.
-- Backfill is implicit via the column DEFAULT — every existing row gets 'RU' on add.

ALTER TABLE users
    ADD COLUMN preferred_language VARCHAR(2) NOT NULL DEFAULT 'RU';

ALTER TABLE users
    ADD CONSTRAINT users_preferred_language_chk CHECK (preferred_language IN ('RU', 'EN'));

COMMENT ON COLUMN users.preferred_language IS
    'ISO 639-1 language code (uppercase) — drives EmailTemplateRenderer locale + Thymeleaf MessageSource lookups. Mirrors com.qleex.users.enums.Language.';
