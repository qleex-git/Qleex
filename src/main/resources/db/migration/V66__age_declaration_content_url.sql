-- Replace the placeholder `/legal/age-declaration-synthetic` URL with the
-- real published page at `/legal/age-declaration` (qleex-web).
--
-- The original V40 seed used the *-synthetic suffix to mark the URL as a
-- temporary placeholder; the rendered page exists now (Phase 4.2 of
-- crystalline-enchanting-eich), so the audit trail's content_url can
-- finally point to a non-404 destination.
--
-- IMPORTANT: existing user_legal_acceptances rows reference the document
-- BY id (uuid), not by content_url, so this UPDATE does NOT invalidate
-- any past acceptances or require re-acceptance. content_url is purely
-- a navigation hint shown in the DSAR export + admin UI.

UPDATE legal_documents
SET content_url = '/legal/age-declaration'
WHERE type = 'AGE_DECLARATION'
  AND locale = 'ru'
  AND content_url = '/legal/age-declaration-synthetic';
