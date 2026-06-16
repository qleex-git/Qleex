-- Cross-surface session isolation: bind each refresh token to the product
-- surface (subdomain) it was minted for, so a session created on one surface
-- (e.g. master.qleex.com) cannot be rotated/replayed on another (admin/support).
--
-- The refresh endpoint (RefreshTokenService.refresh) rejects a rotation whose
-- request surface differs from this column. NULL = legacy row issued before this
-- migration: refreshable once, then stamped with the request surface on rotation
-- (graceful, no forced logout). Enum-as-TEXT with CHECK, per the schema convention.
ALTER TABLE refresh_tokens
    ADD COLUMN surface TEXT;

ALTER TABLE refresh_tokens
    ADD CONSTRAINT refresh_tokens_surface_check
        CHECK (surface IS NULL OR surface IN ('CLIENT', 'MASTER', 'ADMIN', 'SUPPORT'));
