-- Rollback for V66__age_declaration_content_url.sql.
-- Restores the synthetic placeholder URL — only safe if the rendered
-- /legal/age-declaration page is also reverted (otherwise the DSAR
-- export will point to a real page while the audit trail says synthetic).
--
-- Generally there's no reason to run this rollback — the new URL is
-- strictly an improvement (real page vs synthetic 404). Provided for
-- forensic symmetry only.

UPDATE legal_documents
SET content_url = '/legal/age-declaration-synthetic'
WHERE type = 'AGE_DECLARATION'
  AND locale = 'ru'
  AND content_url = '/legal/age-declaration';
