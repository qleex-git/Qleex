-- Staff (ADMIN/SUPPORT) hardening: forced password change + invite tokens.
--
-- (1) users.must_change_password — set true when a staff account is seeded or
--     invited with a TEMPORARY password; cleared by the self-service
--     change-password endpoint. A request-time interceptor blocks every staff
--     endpoint except change-password/logout while this is true. Additive,
--     defaults false → existing rows + all non-staff users are unaffected.
--
-- (2) staff_invite_tokens — single-use, short-TTL confirm-email links for newly
--     invited staff (login blocked until the EMAIL identity is verified via the
--     emailed link). Mirrors magic_link_tokens (V74): token stored only as a
--     SHA-256 hash, raw token lives only in the email; consumed_at enforces
--     single use under a pessimistic lock. target_role is bound at invite time
--     (ADMIN/SUPPORT) for audit + so confirm can't change the granted role.

ALTER TABLE users ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT false;

CREATE TABLE staff_invite_tokens (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    identifier   TEXT NOT NULL,                 -- lower-cased staff email
    target_role  TEXT NOT NULL,
    token_hash   TEXT NOT NULL,
    expires_at   TIMESTAMPTZ NOT NULL,
    consumed_at  TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT staff_invite_tokens_target_role_check
        CHECK (target_role = ANY (ARRAY['ADMIN'::text, 'SUPPORT'::text]))
);

-- Single-use lookup by token_hash; unique guards a (cosmic) hash dup.
CREATE UNIQUE INDEX ux_staff_invite_tokens_token_hash ON staff_invite_tokens (token_hash);
-- Per-identifier rate-limit / latest-invite scan.
CREATE INDEX idx_staff_invite_tokens_identifier_created ON staff_invite_tokens (identifier, created_at);
-- Cleanup scheduler sweep by created_at (leading col of the index above is
-- identifier, so a standalone created_at index backs the cleanup DELETE).
CREATE INDEX idx_staff_invite_tokens_created_at ON staff_invite_tokens (created_at);
