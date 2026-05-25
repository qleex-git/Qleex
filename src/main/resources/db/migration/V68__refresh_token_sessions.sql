-- V68: enrich refresh_tokens for the /me/sessions surface (Stage 2 of plan
-- snazzy-swinging-river.md).
--
-- Added columns:
--   session_id        — UUID per logical session. Encoded in JWT `sid` claim so
--                       the API can tell which RT row corresponds to the caller's
--                       current session (used for `isCurrent` + "revoke-all-other").
--                       UNIQUE so it doubles as a stable per-session handle.
--   last_used_at      — bumped at refresh-rotation only (throttled, NOT per-request);
--                       used for sorting + "Last active 5 min ago" UX label.
--   user_agent_short  — first 160 chars of UA; enough for device-type icon parsing,
--                       short enough to keep the hot table compact.
--   ip_prefix         — /24 for IPv4, /48 for IPv6. PD-minimisation under 152-ФЗ
--                       ст. 5: we need enough to flag "Москва (95.x.x.x)" but not
--                       the full address.
--
-- All columns are additive + nullable / defaulted, so the migration is a
-- metadata-only ALTER on PG18 (no table rewrite, no exclusive lock beyond
-- the catalog update).
--
-- Backfill session_id for pre-V68 rows: gen_random_uuid() per row so the
-- UNIQUE constraint is satisfiable. Existing sessions become "anonymous in
-- the list but revokable" — they have a sid, the FE just doesn't know it
-- (those clients will hit a refresh soon and pick up the new flow).

ALTER TABLE refresh_tokens
  ADD COLUMN session_id       UUID,
  ADD COLUMN last_used_at     TIMESTAMP WITH TIME ZONE,
  ADD COLUMN user_agent_short VARCHAR(160),
  ADD COLUMN ip_prefix        VARCHAR(48);

-- Backfill: every existing row gets a fresh sid; lastUsedAt mirrors createdAt
-- so the list isn't misleadingly empty for legacy sessions.
UPDATE refresh_tokens
   SET session_id   = gen_random_uuid(),
       last_used_at = created_at
 WHERE session_id IS NULL;

ALTER TABLE refresh_tokens
  ALTER COLUMN session_id SET NOT NULL,
  ADD CONSTRAINT refresh_tokens_session_id_unique UNIQUE (session_id);

-- Index used by /me/sessions list (user-scoped, sorted by recency).
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_user_last_used
  ON refresh_tokens (user_id, last_used_at DESC);

COMMENT ON COLUMN refresh_tokens.session_id IS
  'Stable per-session UUID. Encoded as JWT `sid` claim. Used for isCurrent + per-session revoke.';
COMMENT ON COLUMN refresh_tokens.last_used_at IS
  'Bumped at refresh-rotation only (throttled). NEVER updated per authenticated request.';
COMMENT ON COLUMN refresh_tokens.user_agent_short IS
  'First 160 chars of User-Agent header. Truncated for compactness + privacy.';
COMMENT ON COLUMN refresh_tokens.ip_prefix IS
  'IP /24 (IPv4) or /48 (IPv6) — never full IP. 152-ФЗ ст.5 data-minimisation.';
