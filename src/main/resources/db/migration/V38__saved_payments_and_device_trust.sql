-- ============================================================
-- V38__saved_payments_and_device_trust.sql
-- ============================================================

-- 1. Trusted devices (risk objects, not auth factors)
CREATE TABLE trusted_devices (
    id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id               UUID NOT NULL REFERENCES users(id),
    device_id             TEXT NOT NULL,
    platform              TEXT NOT NULL DEFAULT 'WEB'
        CHECK (platform IN ('WEB', 'ANDROID', 'IOS', 'TMA')),
    device_name           TEXT,
    trust_status          TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (trust_status IN ('PENDING', 'TRUSTED', 'REVOKED')),
    trusted_at            TIMESTAMPTZ,
    trust_expires_at      TIMESTAMPTZ,
    first_seen_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_ip_hash          TEXT,
    last_ua_hash          TEXT,
    fingerprint_hash      TEXT,
    revoked_reason        TEXT
        CHECK (revoked_reason IS NULL OR revoked_reason IN (
            'EXPIRED', 'USER_REQUEST', 'ACCOUNT_DELETION',
            'FINGERPRINT_DRIFT', 'CONSECUTIVE_FAILURES', 'ADMIN_ACTION'
        )),
    attestation_provider  TEXT
        CHECK (attestation_provider IS NULL OR
               attestation_provider IN ('PLAY_INTEGRITY', 'APP_ATTEST', 'DEVICE_CHECK')),
    attestation_status    TEXT
        CHECK (attestation_status IS NULL OR
               attestation_status IN ('VERIFIED', 'FAILED', 'NOT_CHECKED')),
    attested_at           TIMESTAMPTZ,
    risk_score            INTEGER NOT NULL DEFAULT 0,
    consecutive_failures  INTEGER NOT NULL DEFAULT 0,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_td_user_device ON trusted_devices(user_id, device_id);
CREATE INDEX idx_td_user_trusted ON trusted_devices(user_id) WHERE trust_status = 'TRUSTED';
CREATE INDEX idx_td_trust_expires ON trusted_devices(trust_expires_at)
    WHERE trust_status = 'TRUSTED';

-- 2. Saved payment methods (provider tokens, not card data)
CREATE TABLE saved_payment_methods (
    id                          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id                     UUID NOT NULL REFERENCES users(id),
    provider                    TEXT NOT NULL DEFAULT 'YOOKASSA'
        CHECK (provider IN ('STUB', 'YOOKASSA')),
    provider_payment_method_id  TEXT NOT NULL,
    payment_method_type         TEXT NOT NULL DEFAULT 'BANK_CARD'
        CHECK (payment_method_type IN ('BANK_CARD')),
    status                      TEXT NOT NULL DEFAULT 'PENDING_BINDING'
        CHECK (status IN ('PENDING_BINDING', 'ACTIVE', 'DEACTIVATED', 'REVOKED', 'EXPIRED')),
    deactivation_reason         TEXT
        CHECK (deactivation_reason IS NULL OR deactivation_reason IN (
            'USER_REQUEST', 'ACCOUNT_DELETION',
            'PROVIDER_PERMISSION_REVOKED', 'PROVIDER_METHOD_RESTRICTED',
            'PROVIDER_FRAUD_SUSPECTED', 'PROVIDER_COUNTRY_FORBIDDEN',
            'CARD_EXPIRED', 'REPEATED_PROVIDER_FAILURES', 'ADMIN_ACTION'
        )),
    usage_type                  TEXT NOT NULL DEFAULT 'CIT_ONLY'
        CHECK (usage_type IN ('CIT_ONLY', 'MIT_ALLOWED')),
    binding_source              TEXT NOT NULL DEFAULT 'PAYMENT'
        CHECK (binding_source IN ('PAYMENT', 'ZERO_AMOUNT_BIND')),
    card_type                   TEXT,
    card_last4                  TEXT,
    card_expiry_month           INTEGER,
    card_expiry_year            INTEGER,
    is_default                  BOOLEAN NOT NULL DEFAULT FALSE,
    consent_given_at            TIMESTAMPTZ,
    consent_source              TEXT
        CHECK (consent_source IS NULL OR consent_source IN ('CHECKOUT_SAVE', 'PROFILE_BIND')),
    consent_ip                  TEXT,
    consent_user_agent          TEXT,
    activated_at                TIMESTAMPTZ,
    deactivated_at              TIMESTAMPTZ,
    last_used_at                TIMESTAMPTZ,
    last_autopay_attempt_at     TIMESTAMPTZ,
    last_autopay_failure_reason TEXT,
    device_id_at_binding        TEXT,
    created_at                  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_active_consent CHECK (status != 'ACTIVE' OR consent_given_at IS NOT NULL)
);
CREATE UNIQUE INDEX uq_spm_provider_method
    ON saved_payment_methods(provider, provider_payment_method_id);
CREATE INDEX idx_spm_user_active
    ON saved_payment_methods(user_id) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX uq_spm_user_default
    ON saved_payment_methods(user_id) WHERE is_default = TRUE AND status = 'ACTIVE';
CREATE UNIQUE INDEX uq_spm_user_card_active
    ON saved_payment_methods(user_id, card_type, card_last4, card_expiry_month, card_expiry_year)
    WHERE status = 'ACTIVE' AND card_last4 IS NOT NULL;

-- 3. Card binding intents (zero-amount binding flow)
CREATE TABLE card_binding_intents (
    id                          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id                     UUID NOT NULL REFERENCES users(id),
    device_id                   TEXT,
    provider                    TEXT NOT NULL DEFAULT 'YOOKASSA'
        CHECK (provider IN ('STUB', 'YOOKASSA')),
    provider_idempotence_key    UUID NOT NULL,
    external_payment_id         TEXT,
    status                      TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'COMPLETED', 'EXPIRED', 'FAILED')),
    consent_given_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    consent_ip                  TEXT,
    consent_user_agent          TEXT,
    expires_at                  TIMESTAMPTZ NOT NULL,
    completed_at                TIMESTAMPTZ,
    created_at                  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_cbi_external ON card_binding_intents(external_payment_id)
    WHERE status = 'PENDING';
CREATE UNIQUE INDEX uq_cbi_pending_external
    ON card_binding_intents(external_payment_id)
    WHERE status = 'PENDING' AND external_payment_id IS NOT NULL;

-- 4. Payment reconfirmation intents (untrusted device step-up)
CREATE TABLE payment_reconfirmation_intents (
    id                          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id                     UUID NOT NULL REFERENCES users(id),
    booking_id                  UUID NOT NULL REFERENCES bookings(id),
    saved_payment_method_id     UUID REFERENCES saved_payment_methods(id),
    device_id                   TEXT,
    provider_idempotence_key    UUID NOT NULL,
    status                      TEXT NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'COMPLETED', 'EXPIRED', 'FAILED')),
    provider_flow_type          TEXT NOT NULL DEFAULT 'REDIRECT'
        CHECK (provider_flow_type IN ('REDIRECT', 'WIDGET', 'MOBILE_SDK')),
    payment_id                  UUID REFERENCES payments(id),
    expires_at                  TIMESTAMPTZ NOT NULL,
    completed_at                TIMESTAMPTZ,
    created_at                  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at                  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uq_pri_payment ON payment_reconfirmation_intents(payment_id)
    WHERE payment_id IS NOT NULL;
CREATE INDEX idx_pri_booking ON payment_reconfirmation_intents(booking_id)
    WHERE status = 'PENDING';

-- 5. Extend payments table
ALTER TABLE payments
    ADD COLUMN saved_payment_method_id UUID REFERENCES saved_payment_methods(id),
    ADD COLUMN save_payment_method_requested BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN device_id TEXT,
    ADD COLUMN reconfirmation_intent_id UUID REFERENCES payment_reconfirmation_intents(id);
