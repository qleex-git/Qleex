package com.qleex.legal.enums

/**
 * Categories of legal document the platform publishes and tracks acceptance
 * for. Maps 1:1 to the V39 `legal_documents.type` CHECK constraint.
 *
 * Mandatory at registration (gates first-time-create): TERMS, PRIVACY,
 * PD_CONSENT, AGE_DECLARATION. The remaining types are accepted later
 * (cookie banner, master-onboarding flow, booking pre-confirmation).
 *
 * AGE_DECLARATION is a self-declaration document — user clicks "I am
 * 18+ and capable" at signup, the rendered page at `/legal/age-declaration`
 * explains the legal basis (ГК ст.21, 124-ФЗ, СанПиН 2.1.3678-20 etc.).
 * Stored as a normal `legal_documents` row so the same audit/version
 * machinery applies (e.g. if law changes the floor age, we bump version).
 */
enum class LegalDocumentType {
    TERMS,
    PRIVACY,
    PD_CONSENT,
    COOKIE_POLICY,
    MASTER_TERMS,
    REFUND_POLICY,
    AGE_DECLARATION,

    // 289-ФЗ (Платформенная экономика) — обязательная публикация с 1 окт 2026.
    // НЕ входят в MANDATORY_AT_SIGNUP — пользователь не должен принимать их
    // отдельным актом, документы reference-only (политика ранжирования + порядок
    // разбора жалоб). Сидятся V63 с effective_at = 2026-10-01.
    RANKING_POLICY,
    DISPUTE_PROCEDURE,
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
