package com.qleex.legal.enums

/**
 * Categories of legal document the platform publishes and tracks acceptance
 * for. Maps 1:1 to the V39 `legal_documents.type` CHECK constraint.
 *
 * Mandatory at registration (gates first-time-create): TERMS, PRIVACY,
 * PD_CONSENT, AGE_DECLARATION. The remaining types are accepted later
 * (cookie banner, master-onboarding flow, booking pre-confirmation).
 *
 * AGE_DECLARATION is a synthetic document — no rendered page; just a
 * legal record that the user clicked "I am 18+" at signup. Stored as a
 * normal `legal_documents` row so the same audit/version machinery
 * applies (e.g. if law changes the floor age, we bump version).
 */
enum class LegalDocumentType {
    TERMS,
    PRIVACY,
    PD_CONSENT,
    COOKIE_POLICY,
    MASTER_TERMS,
    REFUND_POLICY,
    AGE_DECLARATION,
    ;

    companion object {
        /**
         * Document types that must be accepted by every new user during
         * the first-time-create code path. Enforced by `LegalGateService`
         * and verified by `AuthControllerLegalGateTest` (Guardrail 1).
         */
        val MANDATORY_AT_SIGNUP: Set<LegalDocumentType> = setOf(
            TERMS, PRIVACY, PD_CONSENT, AGE_DECLARATION,
        )
    }
}
