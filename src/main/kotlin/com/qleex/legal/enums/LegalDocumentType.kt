package com.qleex.legal.enums

/**
 * Categories of legal document the platform publishes and tracks acceptance
 * for. Maps 1:1 to the V39 `legal_documents.type` CHECK constraint.
 *
 * **Click-wrap mandatory at registration (gates first-time-create)**:
 * PD_CONSENT only. 156-ФЗ от 24.06.2025 + 152-ФЗ ст.9 require explicit
 * affirmative checkbox specifically for ПДн-consent — bundling forbidden.
 *
 * **Browse-wrap acceptance (recorded server-side at registration)**:
 * TERMS (ГК ст.435 civil-law oferta, acceptance via conclusive action
 * per ст.438 ч.3 — clicking «Создать аккаунт») and PRIVACY (152-ФЗ
 * ст.18.1 ч.2 publication, no user consent required — disclosure
 * sufficient). Both written to `user_legal_acceptances` with
 * `acceptance_mode = BROWSE` so the audit trail is complete; the
 * registration footer carries the visible disclosure.
 *
 * AGE_DECLARATION is no longer a separate click — server derives
 * 18+ verification from the mandatory `birthDate` field on the consent
 * step (computed via `Period.between` against server clock). The
 * document row is kept for back-compat / forensic reference but is
 * NOT recorded as a per-user acceptance row in the new flow.
 *
 * Other types (cookie banner, master-onboarding flow, booking
 * pre-confirmation) are accepted later in their dedicated contexts.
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
         * Document types that must be **click-wrap accepted** by every new
         * user during the first-time-create code path. Enforced by
         * `LegalGateService` and verified by `AuthControllerLegalGateTest`
         * (Guardrail 1).
         *
         * Only PD_CONSENT — 156-ФЗ от 24.06.2025 forbids browse-wrap for
         * ПДн-consent. TERMS + PRIVACY are still recorded as acceptance
         * rows (with `acceptance_mode = BROWSE`) but appended server-side
         * in `AuthService.completePendingRegistration`, not validated as
         * mandatory in the client payload.
         */
        val MANDATORY_AT_SIGNUP: Set<LegalDocumentType> = setOf(PD_CONSENT)

        /**
         * Document types appended server-side as browse-wrap acceptance
         * rows during registration. The user's click on «Создать аккаунт»
         * + the visible footer disclosure («Создавая аккаунт, вы
         * подтверждаете, что ознакомлены с …») constitute the acceptance
         * act per ГК ст.438 ч.3 (conclusive action) for T&C and the
         * 152-ФЗ ст.18.1 publication acknowledgement for Privacy.
         */
        val BROWSE_WRAP_AT_SIGNUP: Set<LegalDocumentType> = setOf(TERMS, PRIVACY)
    }
}
