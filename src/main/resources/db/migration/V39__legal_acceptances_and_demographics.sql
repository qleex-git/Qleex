-- L1+L2 Legal-document acceptance infrastructure + user demographics.
--
-- Covers:
--   1. legal_documents          — versioned legal document registry (ToS / Privacy /
--                                 PD_CONSENT / Cookie / Refund / Master Terms / AGE_DECLARATION).
--   2. user_legal_acceptances   — immutable per-user acceptance records with full audit
--                                 (IP / UA / requestId / version), supports withdrawal.
--   3. users                    — gender, birth_date, age_declared_at fields (152-ФЗ ст.9 ч.6
--                                 18+ self-declaration; gender + birth_date editable in profile).
--
-- Bundling per reviewer recommendation 2026-05-09: one DB roundtrip for the whole legal
-- + demographics surface so we don't ship V39 + V40 + V41 for what is logically one feature.
--
-- Why split documents from existing consent_preferences:
--   consent_preferences = COOKIES / ANALYTICS / MARKETING preferences (toggleable).
--   legal_documents     = signed contracts (ToS, etc) — immutable, versioned, history matters.
-- Different audit semantics. Different lifecycle (preferences flip; acceptances are append-only).

-- ── 1. legal_documents ────────────────────────────────────────────────
-- Each row = one published version of a legal document. Composite unique
-- on (type, version, locale) — same type can have many versions, each
-- version exists per locale (ru / en / etc).
--
-- `effective_at` is when the version becomes the binding text. Bumping
-- the version row (by inserting a new (type, version+1, locale) row +
-- setting deprecated_at on the previous) triggers re-acceptance prompts
-- for users whose latest accepted version < current.
--
-- `content_hash` is sha256 of the rendered document text — allows a
-- client to detect "this version was tampered with after I accepted".
-- `content_url` points at the published page (e.g. /legal/terms).

CREATE TABLE legal_documents (
    id             UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    type           VARCHAR(32)  NOT NULL,
    version        INT          NOT NULL,
    locale         VARCHAR(8)   NOT NULL DEFAULT 'ru',
    effective_at   TIMESTAMPTZ  NOT NULL,
    content_hash   VARCHAR(64)  NOT NULL,
    content_url    VARCHAR(255) NOT NULL,
    deprecated_at  TIMESTAMPTZ,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT legal_documents_type_chk CHECK (
        type IN (
            'TERMS', 'PRIVACY', 'PD_CONSENT', 'COOKIE_POLICY',
            'MASTER_TERMS', 'REFUND_POLICY', 'AGE_DECLARATION'
        )
    ),
    CONSTRAINT legal_documents_version_chk CHECK (version >= 1),
    CONSTRAINT legal_documents_unique UNIQUE (type, version, locale)
);

CREATE INDEX idx_legal_documents_current
    ON legal_documents (type, locale, version DESC)
    WHERE deprecated_at IS NULL;

COMMENT ON TABLE legal_documents IS
    'Versioned legal document registry. New version = INSERT with version+1 + UPDATE prev.deprecated_at. content_hash detects post-acceptance tampering.';

-- ── 2. user_legal_acceptances ─────────────────────────────────────────
-- Append-only per (user, document) acceptance log. Withdrawing sets
-- withdrawn_at on the row but keeps it (legal evidence chain).
--
-- document_version is denormalised from legal_documents.version at
-- write time so even if the source row is later edited (admin error,
-- etc), the recorded "what user saw" stays exact.
--
-- request_id ties this row to the http request that produced it,
-- letting forensic queries cross-reference audit_events.

CREATE TABLE user_legal_acceptances (
    id                  UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id             UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    document_id         UUID         NOT NULL REFERENCES legal_documents(id),
    document_version    INT          NOT NULL,
    accepted_at         TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ip_address          VARCHAR(64),
    user_agent          VARCHAR(512),
    request_id          VARCHAR(64),
    withdrawn_at        TIMESTAMPTZ,
    withdrawal_reason   VARCHAR(500),
    CONSTRAINT user_legal_acceptances_version_chk CHECK (document_version >= 1)
);

CREATE INDEX idx_user_legal_acceptances_user_recent
    ON user_legal_acceptances (user_id, accepted_at DESC);

CREATE INDEX idx_user_legal_acceptances_document
    ON user_legal_acceptances (document_id);

-- Active (not-withdrawn) acceptances per user — the lookup hot path
-- when checking "did user accept current version of TERMS?".
CREATE INDEX idx_user_legal_acceptances_active
    ON user_legal_acceptances (user_id, document_id)
    WHERE withdrawn_at IS NULL;

COMMENT ON TABLE user_legal_acceptances IS
    'Immutable per-user legal-document acceptance log. Withdrawal sets withdrawn_at; row is never deleted.';

-- ── 3. users — demographics ───────────────────────────────────────────
-- Three additions:
--   gender            : NOT_SPECIFIED / MALE / FEMALE — defaults to NOT_SPECIFIED
--                       (privacy-respecting; user opts in explicitly).
--   birth_date        : optional self-declared DOB. Used for service personalization
--                       (master-recommendation by age range). Validated ≥18 years
--                       at registration; ≥14 years on profile edits to absorb typos.
--                       NOT a substitute for the AGE_DECLARATION acceptance.
--   age_declared_at   : timestamp of the binding 18+ declaration at signup.
--                       IMMUTABLE post-set — application code rejects updates.

ALTER TABLE users
    ADD COLUMN gender VARCHAR(16) NOT NULL DEFAULT 'NOT_SPECIFIED',
    ADD COLUMN birth_date DATE,
    ADD COLUMN age_declared_at TIMESTAMPTZ;

ALTER TABLE users
    ADD CONSTRAINT users_gender_chk
    CHECK (gender IN ('NOT_SPECIFIED', 'MALE', 'FEMALE'));

COMMENT ON COLUMN users.gender IS
    'Self-declared gender for service personalization. NOT_SPECIFIED is the privacy-respecting default. Editable from /settings/profile.';

COMMENT ON COLUMN users.birth_date IS
    'Optional self-declared date of birth. Validated ≥18 years at signup, ≥14 years on profile edits. NOT a binding age proof — see age_declared_at for the legally-binding declaration.';

COMMENT ON COLUMN users.age_declared_at IS
    'Timestamp of the binding 18+ self-declaration recorded at registration via the AGE_DECLARATION legal-document acceptance flow. IMMUTABLE post-set — enforced by application code.';
