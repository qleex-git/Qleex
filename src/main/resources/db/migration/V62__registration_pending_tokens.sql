-- Two-stage registration: pending-token table for OTP-verify → consent → account flow.
-- See ~/.claude/plans/crystalline-enchanting-eich.md Rev 2 + docs/audits/auth-consent-redesign-2026-05-23.md.
--
-- When a user verifies OTP successfully but did NOT send registrationData
-- (default + only signup path since 2026-05-23), backend issues an opaque
-- single-use token (SHA-256 stored) here instead of creating the user right
-- away. The consent screen on the frontend then POSTs the raw token + legal
-- acceptances to /auth/registration/complete, which consumes this row and
-- creates the user via the strict findOrCreateUserWithLegalGate (which is
-- still reachable via the legacy bundle-on-verify path for cached old
-- clients — that path bypasses this table entirely).
--
-- Retention: 10 min TTL (app.auth.registration-pending.ttl-seconds:600) + up
-- to 60 min until cleanup scheduler tick = max ~70 min total. After — hard
-- DELETE by RegistrationPendingTokenCleanupScheduler.
--
-- Legal basis for storing the row before explicit ст.9 consent:
-- 152-ФЗ ст.6 ч.1 п.5 — «меры до заключения договора по инициативе субъекта
-- персональных данных». Storage minimised: NO ip, NO ua, NO name/age/gender
-- — those are collected on the post-consent step.
--
-- Rollback: db/migration-rollback/V62_rollback.sql

CREATE TABLE registration_pending_tokens (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    token_hash        CHAR(64) NOT NULL UNIQUE,        -- SHA-256 hex of the raw 32-byte URL-safe base64 token
    provider          VARCHAR(32) NOT NULL,             -- AuthProvider enum name (PHONE / EMAIL / TELEGRAM / GOOGLE / APPLE)
    provider_user_id  VARCHAR(254) NOT NULL,            -- normalized (lowercased email per RFC 5321 max, normalized E.164 phone)
    account_context   VARCHAR(16) NOT NULL,             -- AccountContext enum name (CLIENT / MASTER)
    expires_at        TIMESTAMPTZ NOT NULL,
    consumed_at       TIMESTAMPTZ,                      -- single-use; UPDATE sets this in compare-and-set
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- One live (unconsumed) pending per (provider, provider_user_id) — supports
-- invalidate-on-reissue UX: if user reloads tab and re-requests OTP, the old
-- pending is marked consumed before a new one is inserted.
CREATE UNIQUE INDEX uq_reg_pending_active_per_identifier
    ON registration_pending_tokens(provider, provider_user_id)
    WHERE consumed_at IS NULL;

-- Cleanup scheduler scan: expired-and-not-yet-consumed.
CREATE INDEX idx_reg_pending_expires_at
    ON registration_pending_tokens(expires_at)
    WHERE consumed_at IS NULL;
