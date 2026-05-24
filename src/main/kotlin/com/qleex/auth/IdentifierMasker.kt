package com.qleex.auth

/**
 * Single source of truth for masking phone / email identifiers before they
 * land in `audit_events.metadata`.
 *
 * **Load-bearing for the V25 audit hash chain.** The trigger
 * `audit_events_hash_chain_fn()` hashes `canonical_audit_payload(metadata::text)`
 * into `current_hash`. Once a row is committed, its metadata bytes are
 * immutable — any code path that re-serialises through a different masker
 * AND writes the result back will trigger a spurious tamper alert in
 * `AuditHashVerifier`.
 *
 * Two pinning tests lock the exact output:
 *  - [com.qleex.auth.MaskIdentifierImmutabilityTest]
 *  - [com.qleex.auth.registration.RegistrationPendingTokenServiceTest]
 *    (the maskIdentifier-* methods)
 *
 * # Why this is an `object`, not duplicated per-class
 *
 * The two producers (`AuthService` and `RegistrationPendingTokenService`)
 * previously kept identical inline copies, which the prior comment correctly
 * called out as a deferred refactor. Extracting here keeps the two test pins
 * exercising the same code path so they cannot drift.
 *
 * # F18 — DO NOT change the format without a chain-rebuild plan
 *
 * The prior "+799***67" shape leaked 4 prefix + 2 suffix digits, enough to
 * correlate against a known MSISDN. The current shape (country-code only)
 * is the minimum safe disclosure. Sentry/log-pipeline scrubbers
 * ([com.qleex.security.LogPiiMasker]) are free to evolve independently
 * because logs are not chained.
 */
object IdentifierMasker {

    /**
     * Phone format: country code only → `+7***`.
     * Email format: first 2 of local + `***@` + first 2 of domain + `***`
     * (or `***` if domain ≤ 4 chars).
     * Anything else: `***`.
     */
    fun mask(id: String): String = when {
        id.startsWith("+") -> id.take(2) + "***"
        id.contains("@") -> {
            val domain = id.substringAfter("@")
            val maskedDomain = if (domain.length > 4) domain.take(2) + "***" else "***"
            id.take(2) + "***@" + maskedDomain
        }
        else -> "***"
    }
}
