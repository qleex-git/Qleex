package com.qleex.notifications.campaigns

import com.qleex.notifications.content.EmailContent
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.notifications.content.EmailTemplateRenderer.AutoSubmittedKind
import com.qleex.users.enums.Language
import org.springframework.stereotype.Component
import java.util.Locale
import java.util.UUID

/**
 * PR-§11.5 B3 — thin wrapper that builds an [EmailContent] for a
 * specific campaign send. Centralises the model construction so the
 * worker (B3b) doesn't reach into [EmailTemplateRenderer.RenderInput]
 * details directly.
 *
 * The template is fixed: `"campaign-body"`. The model keys are:
 *  - subject       — operator's [EmailCampaign.subject]
 *  - previewText   — short subject-echo (used by mailbox preview pane)
 *  - bodyHtml      — operator-authored, already-sanitised HTML
 *  - bodyPlain     — plain-text companion for multipart/alternative
 *
 * The kind is fixed to [AutoSubmittedKind.AUTO_GENERATED] — campaigns
 * are scheduler-triggered with no user action, so RFC 3834 says the
 * `Auto-Submitted` header value must be `auto-generated`.
 */
@Component
class EmailCampaignRenderer(
    private val templateRenderer: EmailTemplateRenderer,
) {
    /**
     * Render the campaign body for one recipient. [deliveryId] is the
     * delivery-row UUID (used by the engagement/webhook plumbing to
     * correlate provider events back to a specific send).
     */
    fun render(
        campaign: EmailCampaign,
        recipientLanguage: Language,
        deliveryId: UUID,
        unsubscribeUrl: String,
    ): EmailContent {
        val locale = Locale.of(recipientLanguage.name.lowercase())
        val model = mapOf<String, Any?>(
            "subject" to campaign.subject,
            "previewText" to campaign.subject,
            "bodyHtml" to campaign.bodyHtmlSanitized,
            // Plain-text companion is auto-derived from the sanitised HTML body
            // — strip tags and collapse whitespace. The B2 sanitiser guarantees
            // a well-formed subset (no script/style/iframe), so naive tag-strip
            // produces a safe, readable plain-text body.
            "bodyPlain" to stripTags(campaign.bodyHtmlSanitized),
            // Footer "manage notifications" link. Without these model keys,
            // Thymeleaf's th:href on the legal_footer.mjml partial evaluates
            // to null and the `<a>` renders with no href — broken UX, 38-ФЗ
            // concern (in-email opt-out mechanism is the unsubscribe). Reuse
            // the per-recipient unsubscribe URL so the footer link does the
            // expected thing (one-click → opt out of PROMO_CAMPAIGNS).
            "manageUrl" to unsubscribeUrl,
            "manageLabel" to if (recipientLanguage == Language.EN) "Unsubscribe" else "Отписаться",
        )
        return templateRenderer.render(
            EmailTemplateRenderer.RenderInput(
                template = TEMPLATE,
                locale = locale,
                deliveryId = deliveryId,
                unsubscribeUrl = unsubscribeUrl,
                model = model,
                autoSubmittedKind = AutoSubmittedKind.AUTO_GENERATED,
            ),
        )
    }

    /**
     * Strip HTML tags + collapse repeated whitespace into spaces. Treats
     * `<br>` / `</p>` / `</li>` / `</div>` as soft line-breaks so the
     * plain-text retains some structure.
     */
    private fun stripTags(html: String): String {
        // Block-level tags get newlines before strip; everything else is
        // collapsed.
        val withBreaks = html
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</p>|</div>|</li>"), "\n")
        val stripped = withBreaks.replace(Regex("<[^>]+>"), "")
        // Collapse 3+ newlines to 2, and trim trailing whitespace per line.
        return stripped
            .lineSequence()
            .map { it.trim() }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    companion object {
        const val TEMPLATE: String = "campaign-body"
    }
}
