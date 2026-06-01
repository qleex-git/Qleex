-- Magic-link passwordless sign-in — single-use, short-TTL token store.
--
-- Separate table (not otp_codes) because the token is a 256-bit random secret,
-- not a 6-digit code, and the lifecycle is single-use (consumed_at) rather than
-- attempt-counted. The account_context is bound at request time from the trusted
-- Host (client.* vs master.*) and is AUTHORITATIVE on verify — the client never
-- supplies it, mirroring AccountContext.resolve()'s anti-escalation design.
--
-- request_ip_prefix / request_user_agent_short capture the requester for the
-- soft device-binding signal (mismatch on consume → audited + new-device alert,
-- never blocked). Token is stored only as SHA-256 hash; the raw token lives only
-- in the email link.

CREATE TABLE magic_link_tokens (
    id                        UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identifier                TEXT NOT NULL,                 -- lower-cased email
    account_context           TEXT NOT NULL,
    token_hash                TEXT NOT NULL,
    expires_at                TIMESTAMPTZ NOT NULL,
    consumed_at               TIMESTAMPTZ,
    created_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
    request_ip_prefix         TEXT,
    request_user_agent_short  TEXT,
    CONSTRAINT magic_link_tokens_account_context_check
        CHECK (account_context = ANY (ARRAY['CLIENT'::text, 'MASTER'::text]))
);

-- Single-use lookup is by token_hash; unique guards against a (cosmic) hash dup.
CREATE UNIQUE INDEX ux_magic_link_tokens_token_hash ON magic_link_tokens (token_hash);
-- Per-identifier rate-limit / cooldown window scan.
CREATE INDEX idx_magic_link_tokens_identifier_created ON magic_link_tokens (identifier, created_at);
-- Cleanup scheduler sweep — by created_at (NOT expires_at) so the sweep never
-- removes a row still inside the rate-limit / cooldown window. The (identifier,
-- created_at) index above can't serve a created_at-only predicate (leading col
-- is identifier), so a standalone created_at index backs the cleanup DELETE.
CREATE INDEX idx_magic_link_tokens_created_at ON magic_link_tokens (created_at);
