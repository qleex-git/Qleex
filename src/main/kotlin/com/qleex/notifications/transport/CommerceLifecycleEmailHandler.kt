package com.qleex.notifications.transport

import com.qleex.auth.StaffAudience
import com.qleex.notifications.delivery.DeliveryResult
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils
import java.util.Locale

/**
 * Phase C2.9 — final cut closing the LifecycleEmailService LoC target.
 *
 * Holds the last 3 unextracted method bodies — they don't fit any of the
 * existing domain handlers cleanly:
 *  - `sendWelcome` — account-lifecycle (first sign-in welcome).
 *  - `sendGiftCardActivated` — commerce recipient notification with
 *    XSS-escape on the buyer's free-form personal message.
 *  - `sendWaitlistSlotAvailable` — commerce time-sensitive nudge that
 *    competes with push + Telegram for the same intent.
 *
 * Grouped together as "non-security, non-export, non-staff-workflow
 * lifecycle/commerce nudges" — the umbrella reflects what's left after
 * C2.2-C2.8 carved out the cohesive domains.
 */
@Component
class CommerceLifecycleEmailHandler(private val pipeline: EmailSendPipeline) {

    fun sendWelcome(
        to: String,
        locale: Locale,
        userDisplayName: String,
        catalogUrl: String,
        audience: StaffAudience? = null,
        /**
         * Получатель — мастер. Аудит писем 2026-08-01: приветствие уходило ТОЛЬКО
         * клиентам, мастер после регистрации не получал ничего. У мастера другой
         * следующий шаг (довести профиль до состояния, в котором его находят),
         * поэтому и шаблон, и подпись кнопки свои.
         */
        master: Boolean = false,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        val template = when {
            master -> "account-welcome-master"
            audience == StaffAudience.ADMIN -> "account-welcome-admin"
            else -> "account-welcome"
        }
        return pipeline.send(
            template = template,
            to = to,
            locale = locale,
            eventType = "ACCOUNT_WELCOME",
            extras = mapOf(
                "userDisplayName" to userDisplayName,
                "ctaUrl" to catalogUrl,
                "ctaLabel" to when {
                    master -> if (isRu) "Перейти в кабинет" else "Open the portal"
                    else -> if (isRu) "Найти мастера" else "Find a master"
                },
            ),
        )
    }

    /**
     * Email leg for `GIFT_CARD_ACTIVATED`. Sent to the gift-card RECIPIENT
     * (buyer already saw payment-receipt). `personalMessage` is the buyer's
     * raw free-form note; HTML-escape + newline→<br> happens HERE so the
     * handler doesn't need to know about XSS protection. The plain-text
     * companion (.txt) gets the un-escaped version. Pass null when the
     * buyer left no note. The non-account-holder disclosure ("someone
     * bought you a gift card") is auto-injected by EmailTemplateRenderer
     * via the GIFT_CARD_RECIPIENT PurposeCategory mapping.
     */
    fun sendGiftCardActivated(
        to: String,
        locale: Locale,
        purchaserName: String?,
        masterContextLine: String,
        amountDisplay: String,
        code: String,
        expiresAtDisplay: String,
        personalMessage: String?,
        catalogUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        // XSS-defence — escape buyer-supplied free-form text before
        // injecting into the template's raw-render slot. Plain-text variant
        // skips the <br> conversion (line breaks are native).
        val personalMessageHtml = personalMessage?.takeIf { it.isNotBlank() }
            ?.let { HtmlUtils.htmlEscape(it).replace("\n", "<br>") }
        val personalMessagePlain = personalMessage?.takeIf { it.isNotBlank() }
        return pipeline.send(
            template = "gift-card-activated",
            to = to,
            locale = locale,
            eventType = "GIFT_CARD_ACTIVATED",
            extras = mapOf(
                "purchaserName" to purchaserName,
                "serviceContextLine" to masterContextLine,
                "amountDisplay" to amountDisplay,
                "code" to code,
                "expiresAt" to expiresAtDisplay,
                "personalMessage" to personalMessageHtml,
                "personalMessagePlain" to personalMessagePlain,
                "ctaUrl" to catalogUrl,
                "ctaLabel" to (if (isRu) "Выбрать мастера" else "Find a master"),
            ),
        )
    }

    /**
     * Email leg for `WAITLIST_SLOT_AVAILABLE`. Time-sensitive — competes
     * with push + Telegram notifications fired by the same handler.
     * Targets the email-only cohort (no push consent, no Telegram link).
     */
    fun sendWaitlistSlotAvailable(
        to: String,
        locale: Locale,
        masterDisplayName: String,
        serviceName: String,
        desiredDateDisplay: String,
        slotPickerUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "waitlist-slot-available",
            to = to,
            locale = locale,
            eventType = "WAITLIST_SLOT_AVAILABLE",
            extras = mapOf(
                "masterDisplayName" to masterDisplayName,
                "serviceName" to serviceName,
                "desiredDate" to desiredDateDisplay,
                "ctaUrl" to slotPickerUrl,
                "ctaLabel" to (if (isRu) "Записаться" else "Book now"),
            ),
        )
    }
}
