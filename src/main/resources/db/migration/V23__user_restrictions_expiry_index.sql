-- V23 — index for auto-lifting expired user restrictions (2026-06).
--
-- user_restrictions is the audit/history of moderation actions; live enforcement
-- runs off users.status (BANNED/SUSPENDED) in JwtAuthFilter. `expires_at` marks
-- when a time-limited SUSPEND should auto-lift; `lifted_at` records that it has
-- been lifted. A future @Scheduled sweep needs to find the due-but-not-yet-lifted
-- rows efficiently:
--     WHERE expires_at IS NOT NULL AND lifted_at IS NULL AND expires_at < now()
-- A partial index over just the active, time-limited subset keeps it tiny (most
-- rows are permanent BANs with NULL expires_at, or already lifted).
--
-- NOTE: the sweep job itself is application-layer and tracked separately — this is
-- only the supporting index. Additive, no backfill.

CREATE INDEX IF NOT EXISTS idx_user_restrictions_pending_expiry
    ON user_restrictions (expires_at)
    WHERE expires_at IS NOT NULL AND lifted_at IS NULL;
