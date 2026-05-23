package com.qleex.auth

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Master switch for the two-stage registration flow (verify → consent →
 * account). Default **false** — production behaviour unchanged until the
 * Stage A→B→C rollout per the plan.
 *
 * When `false`: a verify call that arrives without `registrationData` for a
 * new user behaves as today — `findOrCreateUserWithLegalGate` throws
 * `BusinessRuleException` and the client must re-submit with the legal
 * bundle.
 *
 * When `true`: the verify path issues a pending-registration token instead
 * of throwing. The frontend is expected to surface the consent screen and
 * POST `/auth/registration/complete` to finalise.
 *
 * Backwards compatibility: when the frontend is the legacy version that
 * **does** bundle `registrationData` on verify, the flag value is irrelevant
 * — the legacy strict path runs unchanged regardless. This is intentional
 * for Stage B (BE flag ON, FE flag OFF in prod).
 *
 * Mirror flag on the frontend: `NEXT_PUBLIC_SPLIT_CONSENT_ENABLED`.
 */
@ConfigurationProperties(prefix = "app.auth.split-consent")
data class AuthSplitConsentProperties(
    val enabled: Boolean = false,
)
