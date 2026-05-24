package com.qleex.legal.enums

/**
 * Way the user expressed acceptance for a given legal document. Persisted in
 * `user_legal_acceptances.acceptance_mode` (V64) so a forensic auditor can
 * tell apart explicit click-wrap consent from passive browse-wrap notice.
 *
 * 156-ФЗ от 24.06.2025 + Roskomnadzor 2025-2026 enforcement reading of
 * 152-ФЗ ст.9 ч.2 require ПДн consent to be a clear affirmative act.
 * Browse-wrap "Нажимая X, вы соглашаетесь..." is no longer accepted as
 * ПДн consent. For T&C (civil-law oferta per ГК ст.435) browse-wrap is
 * still acceptable. The column makes that distinction explicit in the
 * audit trail.
 *
 * Default: [CLICK] for back-compat with V39-V63 rows where every row was
 * implicitly an explicit checkbox tick (the only flow that existed). New
 * rows should set explicitly.
 */
enum class AcceptanceMode {
    /** User actively ticked an explicit checkbox before submit unlocked. */
    CLICK,

    /**
     * User clicked a submit button that carried a disclosure microcopy
     * referencing the document (browse-wrap). Acceptable for civil-law
     * oferta acceptance (Terms of Use) but NOT for 152-ФЗ ст.9 ПДн
     * consent — never use BROWSE for PD_CONSENT / AGE_DECLARATION /
     * marketing rows.
     */
    BROWSE,
}
