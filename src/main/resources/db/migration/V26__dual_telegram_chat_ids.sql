-- 0. Sanity check
DO $$
DECLARE dup_count INTEGER;
BEGIN
    SELECT COUNT(*) INTO dup_count FROM (
        SELECT telegram_chat_id, COUNT(*)
        FROM users WHERE telegram_chat_id IS NOT NULL
        GROUP BY telegram_chat_id HAVING COUNT(*) > 1
    ) dupes;
    IF dup_count > 0 THEN
        RAISE EXCEPTION 'Found % duplicate telegram_chat_id values.', dup_count;
    END IF;
END $$;

-- 1. Dual Telegram chat IDs
ALTER TABLE users ADD COLUMN telegram_client_chat_id BIGINT;
ALTER TABLE users ADD COLUMN telegram_master_chat_id BIGINT;

UPDATE users SET telegram_client_chat_id = telegram_chat_id
    WHERE telegram_chat_id IS NOT NULL;

ALTER TABLE users DROP COLUMN telegram_chat_id;

ALTER TABLE users ADD CONSTRAINT uq_users_tg_client_chat UNIQUE (telegram_client_chat_id);
ALTER TABLE users ADD CONSTRAINT uq_users_tg_master_chat UNIQUE (telegram_master_chat_id);

-- 2. Bot context on telegram_login_sessions
ALTER TABLE telegram_login_sessions
    ADD COLUMN bot_context TEXT NOT NULL DEFAULT 'CLIENT'
    CHECK (bot_context IN ('CLIENT', 'MASTER'));

-- 3. Bot context on telegram_link_tokens
ALTER TABLE telegram_link_tokens
    ADD COLUMN bot_context TEXT NOT NULL DEFAULT 'CLIENT'
    CHECK (bot_context IN ('CLIENT', 'MASTER'));
