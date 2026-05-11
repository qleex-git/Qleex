-- Sprint 4+ — ФНС НПД Partner integration + ИНН status verification.
--
-- Two related workstreams in one migration:
--
-- A) ИНН status verification (Phase A, public statusnpd.nalog.ru endpoint):
--    Three columns on master_profiles to track async verification of declared
--    ИНН via the public ФНС endpoint statusnpd.nalog.ru/api/v1/tracker/
--    taxpayer_status. Free, 2 req/min/IP. Caller schedules retries until the
--    response confirms taxpayer status.
--
--    inn_verify_attempts / inn_verify_last_error / inn_verify_next_attempt_at
--    plumbing for InnVerificationRetryScheduler.
--    inn_verified_via — provenance of the verification (which provider
--    confirmed): FNS_NPD / DADATA / MANUAL_BY_ADMIN / SELF_DECLARED (default).
--
-- B) ФНС НПД Partner integration (deferred until FNS issues КТИР+КПЭ certs):
--    Once Qleex registers as «информационный партнёр НПД», masters grant
--    permissions via «Мой налог» → Партнёры → выбирают Qleex. Platform
--    issues чеки + cancels them on master's behalf via SOAP/mTLS API
--    (apinpd.nalog.ru:4430).
--
--    Until the certificate arrives, FnsNpdPartnerStubAdapter intercepts
--    calls and surfaces «Подключение к ФНС находится в стадии активации»
--    to operators. Schema is laid out now so we don't need a follow-up
--    migration when the certificate lands.
--
-- See docs/legal/fns-npd-partner-integration.md (forthcoming) for the full
-- onboarding workflow + SOAP method inventory.

ALTER TABLE master_profiles
    -- Phase A — ИНН status verification
    ADD COLUMN inn_verify_attempts INT NOT NULL DEFAULT 0,
    ADD COLUMN inn_verify_last_error TEXT,
    ADD COLUMN inn_verify_next_attempt_at TIMESTAMPTZ,
    ADD COLUMN inn_verified_via VARCHAR(32),

    -- Phase B — ФНС partner binding
    ADD COLUMN fns_bind_status VARCHAR(16) NOT NULL DEFAULT 'NOT_BOUND'
        CHECK (fns_bind_status IN ('NOT_BOUND', 'PENDING', 'BOUND', 'REVOKED', 'FAILED')),
    ADD COLUMN fns_bound_at TIMESTAMPTZ,
    ADD COLUMN fns_revoked_at TIMESTAMPTZ,
    -- Permission set granted by master (JSONB array of FnsPermission codes
    -- — INCOME_REGISTRATION, CANCEL_INCOME, INCOME_LIST, INCOME_SUMMARY,
    -- TAXPAYER_UPDATE, etc.). Re-fetched daily via getGrantedPermissions
    -- to detect master-side revocations.
    ADD COLUMN fns_granted_permissions JSONB,
    ADD COLUMN fns_last_verified_at TIMESTAMPTZ,
    -- FNS-side requestId for the in-flight bind request. NULL when no
    -- request is pending. Used by the scheduler to poll bind status.
    ADD COLUMN fns_request_id VARCHAR(64),
    ADD COLUMN fns_bind_intent_at TIMESTAMPTZ;

CREATE INDEX idx_master_profiles_inn_verify_pending
    ON master_profiles (inn_verify_next_attempt_at)
    WHERE inn IS NOT NULL
      AND inn_verified_at IS NULL
      AND inn_verify_attempts < 10;

-- Partial index for the FnsNpdPartnerPollScheduler — finds masters whose
-- last permission verification is older than 24h or who have a PENDING
-- bind request.
CREATE INDEX idx_master_profiles_fns_re_verify
    ON master_profiles (fns_last_verified_at)
    WHERE fns_bind_status = 'BOUND';

CREATE INDEX idx_master_profiles_fns_pending
    ON master_profiles (fns_bind_intent_at)
    WHERE fns_bind_status = 'PENDING';

COMMENT ON COLUMN master_profiles.inn_verify_attempts IS
    'Number of ИНН verification attempts. Increments on each scheduled probe; capped at 10 before manual review.';
COMMENT ON COLUMN master_profiles.inn_verified_via IS
    'Provider that confirmed the ИНН: FNS_NPD (statusnpd.nalog.ru), DADATA (suggestions.dadata.ru), MANUAL_BY_ADMIN (admin override), SELF_DECLARED (default — un-verified).';
COMMENT ON COLUMN master_profiles.fns_bind_status IS
    'Master FNS НПД partner-binding status. NOT_BOUND = no intent yet. PENDING = master initiated bind (request awaiting confirmation in «Мой налог»). BOUND = active partner, can issue чеки. REVOKED = master pulled the rug. FAILED = FNS rejected the request.';
COMMENT ON COLUMN master_profiles.fns_granted_permissions IS
    'JSONB array of permission codes granted by master. Example: ["INCOME_REGISTRATION","CANCEL_INCOME","INCOME_LIST"]. Re-fetched daily.';
