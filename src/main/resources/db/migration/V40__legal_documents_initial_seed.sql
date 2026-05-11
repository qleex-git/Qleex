-- Initial seed of legal_documents (V40, depends on V39).
--
-- Without seeded rows the LegalGateService.assertAcceptanceComplete check
-- fails on the very first user registration with "Документ X не опубликован"
-- because findCurrent(TYPE, "ru") returns null. That would brick the
-- first-time-create flow on every fresh deploy.
--
-- The seeded rows reference content URLs that match the frontend route
-- table (V40 = backend; the actual rendered pages land in Sprint 3).
-- Until those pages are wired, the LegalFooter still works because the
-- URLs are valid even before content lands (Next.js 404 vs missing
-- backend row are different failure modes — the latter blocks
-- registration entirely).
--
-- Versions all start at 1. content_hash is a placeholder ('initial-1')
-- — used only for tampering detection (not enforced today; future
-- improvement will compare against the rendered page hash).
--
-- Idempotency: composite UNIQUE (type, version, locale) on legal_documents
-- means re-running the seed crashes loudly. We use ON CONFLICT DO NOTHING
-- so a re-run on a partially-seeded DB (e.g. after manually inserting one
-- row) is safe.
--
-- After ООО registration + lawyer-approved final text, operators bump
-- versions via a fresh INSERT (version+1) + UPDATE prev.deprecated_at,
-- then publish. requiresReacceptance() then prompts every user.

INSERT INTO legal_documents (type, version, locale, effective_at, content_hash, content_url)
VALUES
    ('TERMS',          1, 'ru', CURRENT_TIMESTAMP, 'initial-1', '/terms'),
    ('PRIVACY',        1, 'ru', CURRENT_TIMESTAMP, 'initial-1', '/privacy'),
    ('PD_CONSENT',     1, 'ru', CURRENT_TIMESTAMP, 'initial-1', '/legal/pd-consent'),
    ('AGE_DECLARATION', 1, 'ru', CURRENT_TIMESTAMP, 'initial-1',
     '/legal/age-declaration-synthetic'),
    ('COOKIE_POLICY',  1, 'ru', CURRENT_TIMESTAMP, 'initial-1', '/legal/cookies'),
    ('REFUND_POLICY',  1, 'ru', CURRENT_TIMESTAMP, 'initial-1', '/legal/refunds'),
    ('MASTER_TERMS',   1, 'ru', CURRENT_TIMESTAMP, 'initial-1', '/legal/master-terms')
ON CONFLICT (type, version, locale) DO NOTHING;

COMMENT ON COLUMN legal_documents.content_hash IS
    'sha256 of the rendered document text. Seed value `initial-1` is replaced when the
     real document text is published. Used for post-acceptance tampering detection.';
