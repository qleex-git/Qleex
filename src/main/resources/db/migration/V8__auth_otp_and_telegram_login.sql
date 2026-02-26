-- OTP codes table (unified for PHONE, EMAIL, TELEGRAM_LOGIN)
CREATE TABLE otp_codes (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identifier  TEXT NOT NULL,
    type        TEXT NOT NULL CHECK (type IN ('PHONE', 'EMAIL', 'TELEGRAM_LOGIN')),
    code_hash   TEXT NOT NULL,
    attempts    INT NOT NULL DEFAULT 0,
    max_attempts INT NOT NULL DEFAULT 5,
    expires_at  TIMESTAMPTZ NOT NULL,
    verified_at TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_otp_codes_identifier_type ON otp_codes (identifier, type);
CREATE INDEX idx_otp_codes_expires_cleanup ON otp_codes (expires_at) WHERE verified_at IS NULL;

-- Telegram login sessions (deep-link auth flow)
CREATE TABLE telegram_login_sessions (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    session_token    TEXT UNIQUE NOT NULL,
    telegram_user_id BIGINT,
    telegram_chat_id BIGINT,
    status           TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'CODE_SENT', 'VERIFIED', 'EXPIRED')),
    expires_at       TIMESTAMPTZ NOT NULL,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_tg_login_sessions_token ON telegram_login_sessions (session_token);
