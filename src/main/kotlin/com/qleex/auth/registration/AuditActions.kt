package com.qleex.auth.registration

/**
 * Audit action constants for the two-stage registration flow. Kept as `const`
 * strings rather than an enum so that adding a new action does not perturb
 * V25 audit-chain enum-ordinal stability (chain hashes the action TEXT, not
 * an ordinal — but enum reorder risk avoided as policy).
 */
object AuditActions {
    const val REGISTRATION_PENDING_ISSUED = "REGISTRATION_PENDING_ISSUED"
    const val REGISTRATION_PENDING_COMPLETED = "REGISTRATION_PENDING_COMPLETED"
    const val REGISTRATION_PENDING_EXPIRED = "REGISTRATION_PENDING_EXPIRED"
    /**
     * Emitted when `/auth/registration/complete` consumed a valid pending
     * token but `LegalGateService.assertAcceptanceComplete` rejected the
     * bundled acceptances (e.g. missing mandatory document, ageDeclared
     * false, birth-date < 18y). The outer `@Transactional` rolls back
     * (token returns to consumed→reverted state, user not created), but
     * the audit row persists because `AuditEventWriter.handle` uses
     * `AFTER_COMPLETION` phase explicitly for this exact failure-audit
     * use case (see AuditService.kt:25-33).
     *
     * Forensic value: an attacker probing the legal-gate boundary via
     * crafted payloads leaves a trail. The matching counter
     * `auth.registration.complete.legal_gate_rejected` powers the
     * `RegistrationCompletionLegalGateRejectSpike` Prometheus alert.
     */
    const val REGISTRATION_PENDING_LEGAL_GATE_REJECTED =
        "REGISTRATION_PENDING_LEGAL_GATE_REJECTED"

    /**
     * Emitted when `/auth/registration/complete` received a payload with
     * `ageDeclared=true` but the server-computed age from `birthDate` is
     * `<18`. Client lied (DevTools manipulation or modified mobile bundle).
     * Forensic value: counts genuine attempts to bypass the 18+ floor; if
     * the rate spikes, frontend or API may be under abuse.
     *
     * Counter: `auth.registration.age_declaration_mismatch{provider=...}`.
     * Audit row carries provider, masked identifier, computed age years.
     */
    const val AGE_DECLARATION_MISMATCH = "AGE_DECLARATION_MISMATCH"
}
