package com.qleex.notifications.content

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * `app.legal.*` — identity disclosure values for the email footer (38-ФЗ ст.18 + 152-ФЗ).
 * Values come from env so the footer is correct the day the юрлицо registration completes.
 *
 * Blank values are intentional: `_partials/legal_footer.mjml` only renders the corresponding
 * line if the field is non-blank, so a pre-registration deploy ships a degraded footer
 * (entity name + support email) instead of a footer with `· ИНН  · ОГРН ·` placeholder text.
 */
@ConfigurationProperties(prefix = "app.legal")
data class LegalProperties(
    val entityName: String = "Qleex",
    val entityInn: String = "",
    val entityOgrn: String = "",
    val entityAddress: String = "",
    val supportEmail: String = "support@qleex.com",
    /**
     * E.164 phone number for the customer-support hotline. Blank by default
     * (pre-юрлицо, pre-call-center). Surfaces in the CTA payload of
     * [com.qleex.notifications.email.EmailVerificationGuard] so the frontend
     * can offer "позвонить в поддержку" alongside the add-email link, AND in
     * the email footer once we add the corresponding partial.
     */
    val supportPhone: String = "",
)
