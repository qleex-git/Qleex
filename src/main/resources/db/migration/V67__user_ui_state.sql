-- V67: per-account UI state (dismissals, preferences).
--
-- Single JSONB column over column-per-flag — same precedent as event_quality_metrics,
-- webhook_event.payload, intake_response.answers. Schema is enforced application-side
-- by UiStateValidator (allowlist enum + per-key validator + size cap).
--
-- "DEFAULT '{}'::jsonb NOT NULL" on PG18 is a metadata-only ALTER — no table rewrite,
-- safe for the prod users table (no exclusive lock beyond the catalog update).
--
-- Replaces device-scoped localStorage flags that leaked across accounts on the same
-- browser. See plan: snazzy-swinging-river.md PR-1.

ALTER TABLE users
ADD COLUMN ui_state JSONB NOT NULL DEFAULT '{}'::jsonb;

COMMENT ON COLUMN users.ui_state IS
  'Per-account UI state: dismissals, preferences. Allowlist-bounded by UiStateValidator
   (server). Unknown keys rejected at API. Total doc size capped at 4KB. Read into
   UserDto.uiState and exposed via GET /api/v1/app/me + PATCH /api/v1/app/me/ui-state.';
