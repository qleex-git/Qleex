-- Staff phishing-resistant MFA (WebAuthn/passkeys) + recovery codes.
--
-- (1) webauthn_credentials — one row per registered passkey. credential_id is the
--     WebAuthn credential handle (base64url), unique. public_key_cose is the COSE
--     public key bytes. sign_count backs clone detection (monotonicity policy:
--     both 0 ⇒ ok for synced platform passkeys; stored>0 & new<=stored ⇒ clone).
--     Once a staff user has ≥1 row the server REQUIRES WebAuthn/recovery and
--     rejects email-OTP (sticky), unless the break-glass flag is on.
--
-- (2) staff_recovery_codes — one-time backup codes (≥64-bit entropy, SHA-256 at
--     rest). Single use (used_at). A recovery login forces re-enrollment + alerts.
--
-- (3) users.must_reenroll_mfa — UX prompt flag (NOT a hard gate): set after a
--     recovery-code login or removal of the last passkey, so the FE nudges the
--     user to register a fresh passkey. The hard mandatory-enroll gate is driven
--     by the app.auth.staff.mfa-required flag + a zero-credential check, not this.
-- All additive; existing rows + non-staff users unaffected.

CREATE TABLE webauthn_credentials (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id         UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    credential_id   TEXT NOT NULL,            -- base64url credential handle
    public_key_cose BYTEA NOT NULL,           -- COSE-encoded public key
    sign_count      BIGINT NOT NULL DEFAULT 0,
    transports      TEXT,                      -- CSV: internal,hybrid,usb,nfc,ble
    aaguid          TEXT,
    label           TEXT,                      -- user-chosen ("MacBook Touch ID")
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_used_at    TIMESTAMPTZ
);

CREATE UNIQUE INDEX ux_webauthn_credentials_credential_id ON webauthn_credentials (credential_id);
CREATE INDEX idx_webauthn_credentials_user ON webauthn_credentials (user_id);

CREATE TABLE staff_recovery_codes (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    code_hash   TEXT NOT NULL,                 -- SHA-256 of the raw code
    used_at     TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX ux_staff_recovery_codes_code_hash ON staff_recovery_codes (code_hash);
CREATE INDEX idx_staff_recovery_codes_user ON staff_recovery_codes (user_id);

ALTER TABLE users ADD COLUMN must_reenroll_mfa BOOLEAN NOT NULL DEFAULT false;
