package com.qleex.notifications.content

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.AftercareEventData
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.payments.PaymentDisplayFormatter
import com.qleex.payments.PaymentsFeatureFlag
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.web.util.HtmlUtils
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Maps `(DomainEventType, BookingNotificationData, RecipientRole)` to a fully-rendered
 * `EmailContent` via [EmailTemplateRenderer]. Translates the inline Russian copy that this
 * class historically owned into model variables consumed by the brand-aligned MJML
 * templates under `templates/email/` (per-event HTML files compiled from MJML sources).
 *
 *  - Subject + preview text come from the i18n bundle via the renderer
 *    (`messages/email/email_<lang>.properties`).
 *  - Per-template `heading` / `intro` strings are passed as model values; for the booking
 *    family we keep the existing Russian copy verbatim so behaviour is identical to the
 *    previous inline `wrapHtmlEmail` path while the cutover is incremental. A follow-up
 *    PR (`feat(email): i18n booking copy`) will lift these into the message bundle so
 *    English recipients get translated booking notifications too.
 *  - Every email carries the eight compliance headers populated by the renderer.
 *
 * Returns the top-level [EmailContent] (subject + htmlBody + plainBody + previewText +
 * headers). The previous nested `EmailContent` (3 fields) and the `wrapHtmlEmail` /
 * `buildPlainText` helpers are removed — they were the inline-string render path that the
 * renderer now subsumes.
 */
@Service
class NotificationContentBuilder(
    private val renderer: EmailTemplateRenderer,
    private val legal: LegalProperties,
    private val paymentsFeatureFlag: PaymentsFeatureFlag,
) {
    private val log = LoggerFactory.getLogger(NotificationContentBuilder::class.java)

    data class SmsContent(val text: String)
    enum class RecipientRole { CLIENT, MASTER }

    /**
     * Build a transactional email for a booking-family event.
     *
     * @param locale recipient's preferred language (drives subject + preview from the i18n
     *               bundle; per-event copy in the model is currently RU-only).
     * @param deliveryId the UUID about to be assigned to the `NotificationDelivery` row.
     *               Becomes the deterministic `Message-ID` and Postbox `Tags["deliveryId"]`.
     * @param unsubscribeUrl pre-signed manage-notifications URL — the caller built it via
     *               `UnsubscribeTokenService.issue(userId, category)` BEFORE calling here so
     *               the URL is bound to the recipient.
     */
    fun buildEmail(
        type: DomainEventType,
        data: BookingNotificationData,
        role: RecipientRole,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
    ): EmailContent? {
        val tz = data.masterTimezone
        val time = formatDateTime(data.startsAt, tz)
        val price = PaymentDisplayFormatter.formatRub(data.priceKopecks)

        val template: String
        val heading: String
        val intro: String
        val extras = mutableMapOf<String, Any?>()

        when (type) {
            DomainEventType.BOOKING_CREATED -> {
                template = "booking-created"
                heading = "Новая запись"
                intro = "Клиент только что записался к вам."
                extras["serviceName"] = data.serviceName
                extras["clientDisplayName"] = (data.clientName ?: "Клиент")
                extras["startsAt"] = "$time · $price"
            }
            DomainEventType.BOOKING_CONFIRMED -> {
                template = "booking-confirmed"
                heading = "Запись подтверждена"
                intro = "Мастер ждёт вас в назначенное время."
                extras["serviceName"] = data.serviceName
                extras["masterDisplayName"] = data.masterDisplayName
                extras["startsAt"] = "$time · $price"
            }
            DomainEventType.BOOKING_CANCELLED -> {
                template = "booking-cancelled"
                val by = when (data.cancelledBy) {
                    CancelledBy.CLIENT -> "клиентом"
                    CancelledBy.MASTER -> "мастером"
                    CancelledBy.SYSTEM -> "системой"
                    null -> ""
                }
                heading = "Запись отменена"
                intro = data.cancelReason
                    ?.let { "Запись отменена $by. Причина: $it" }
                    ?: "Запись отменена $by."
                extras["serviceName"] = data.serviceName
                extras["startsAt"] = time
                extras["cancelledByText"] = "Отменено $by"
            }
            DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED -> {
                template = "booking-completed"
                heading = "Спасибо за визит"
                intro = "Поделитесь впечатлениями — мастеру важна ваша обратная связь."
                extras["serviceName"] = data.serviceName
                extras["masterDisplayName"] = data.masterDisplayName
            }
            DomainEventType.BOOKING_RESCHEDULED -> return null // handled by buildRescheduleEmail
            DomainEventType.REMINDER_24H -> {
                template = "reminder-24h"
                heading = "Напоминание: запись завтра"
                intro = if (role == RecipientRole.CLIENT) "Не забудьте про визит к мастеру." else "Напоминание: завтра у вас приём."
                extras["serviceName"] = data.serviceName
                extras["startsAt"] = time
                extras["counterpartyLabel"] = if (role == RecipientRole.CLIENT) "Мастер" else "Клиент"
                extras["counterpartyDisplayName"] = if (role == RecipientRole.CLIENT) data.masterDisplayName else ((data.clientName ?: "Клиент"))
            }
            DomainEventType.REMINDER_1H -> {
                template = "reminder-1h"
                heading = "Через час"
                intro = if (role == RecipientRole.CLIENT)
                    "Записан(а) на ближайший час."
                else
                    "Через час начинается приём."
                extras["serviceName"] = data.serviceName
                extras["counterpartyLabel"] = if (role == RecipientRole.CLIENT) "Мастер" else "Клиент"
                extras["counterpartyDisplayName"] = if (role == RecipientRole.CLIENT) data.masterDisplayName else ((data.clientName ?: "Клиент"))
            }
            DomainEventType.REVIEW_CREATED -> {
                template = "review-created"
                heading = "Новый отзыв"
                intro = "Клиент оставил отзыв за услугу ${data.serviceName}. Откройте приложение, чтобы ответить."
                extras["clientDisplayName"] = (data.clientName ?: "Клиент")
                // Without rating + body in BookingNotificationData, the template falls back
                // to the intro line; future event payload extension wires real review text.
                extras["ratingStars"] = "★★★★★"
                extras["reviewSnippet"] = "Откройте приложение, чтобы прочитать целиком."
            }
            // PR-9 — no-show client email. Same template for both manual + auto
            // (master-marked vs system-auto); copy is intentionally identical
            // because the client-facing impact is the same.
            DomainEventType.BOOKING_NO_SHOW, DomainEventType.AUTO_NO_SHOW -> {
                template = "booking-no-show"
                heading = "Запись отмечена как неявка"
                intro = if (type == DomainEventType.AUTO_NO_SHOW) {
                    "Запись автоматически закрыта со статусом неявки. " +
                        "Если это ошибка, свяжитесь с мастером."
                } else {
                    "Мастер отметил запись как неявку. " +
                        "Если это ошибка, свяжитесь с мастером."
                }
                extras["serviceName"] = data.serviceName
                extras["startsAt"] = time
                // Template uses {counterpartyLabel}/{counterpartyDisplayName} in the
                // shared booking-card partial; client recipient → counterparty=master.
                extras["counterpartyLabel"] = "Мастер"
                extras["counterpartyDisplayName"] = data.masterDisplayName
                // Fee-text row was removed from booking-no-show.mjml in the PR-9
                // review fix — MJML strips `th:if` from <mj-text> so the empty-row
                // case rendered an unconditional empty <div>. Re-add the row using
                // a wrapping <span th:if> pattern (see booking-confirmed.mjml:42)
                // when late-cancellation fee policy lands, and populate via extras.
            }
            else -> return null
        }

        return renderTransactional(
            template = template,
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = heading,
            intro = intro,
            cta = cta,
            extras = extras,
        )
    }

    fun buildRescheduleEmail(
        data: RescheduleEventData,
        role: RecipientRole,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
    ): EmailContent {
        val tz = data.masterTimezone
        val oldTime = formatDateTime(data.oldStartsAt, tz)
        val newTime = formatDateTime(data.newStartsAt, tz)

        val intro = if (role == RecipientRole.CLIENT)
            "Время вашей записи изменилось. Мастер ${data.masterDisplayName}."
        else
            "Время записи изменилось."

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "oldStartsAt" to oldTime,
            "newStartsAt" to newTime,
        )

        return renderTransactional(
            template = "booking-rescheduled",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "Запись перенесена",
            intro = intro,
            cta = cta,
            extras = extras,
        )
        // (Stale `!!` removed in PR-9 review: renderTransactional returns
        // non-nullable EmailContent; the bang was vestigial from an earlier
        // nullable-return signature.)
    }

    /**
     * Aftercare email — single recipient (client). The master's free-form
     * `aftercareContent` is HTML-escaped + newline-converted to `<br>` so the
     * existing `aftercare-instructions.mjml` template's raw-render
     * (`[(${instructionsHtml})]`) cannot become an XSS sink even if a master
     * pastes scriptable HTML into their aftercare instructions.
     *
     * Signature mirrors [buildRescheduleEmail]: separate from the
     * generic [buildEmail] dispatch because the payload type is
     * [AftercareEventData], not [BookingNotificationData].
     */
    fun buildAftercareEmail(
        data: AftercareEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
    ): EmailContent {
        // Defence against XSS via master-authored aftercare text — escape HTML
        // entities first, then promote `\n` to `<br>` so paragraph breaks survive
        // the escape. The template uses Thymeleaf raw-render `[(${...})]` for
        // formatted output; without sanitisation, a `<script>` in the master's
        // text would execute in the recipient's mail client.
        val instructionsHtml = HtmlUtils.htmlEscape(data.aftercareContent)
            .replace("\n", "<br>")

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "masterDisplayName" to data.masterName,
            "instructionsHtml" to instructionsHtml,
        )

        return renderTransactional(
            template = "aftercare-instructions",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "Уход после процедуры",
            intro = "Мастер ${data.masterName} оставил для вас рекомендации по уходу.",
            cta = cta,
            extras = extras,
        )
    }

    /**
     * Common path: builds the renderer model with the role-aware copy + footer-common
     * values, calls the renderer, returns the result. Footer values are sourced from
     * [LegalProperties] so empty/blank fields render a degraded but legally-acceptable
     * footer pre-юрлицо registration.
     *
     * The "transactional" name distinguishes this from a future `renderMarketing` overload
     * that would supply the prominent unsubscribe block + Postbox `broadcast` config-set.
     */
    private fun renderTransactional(
        template: String,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        heading: String,
        intro: String,
        cta: DeepLinkBuilder.EmailCta?,
        extras: Map<String, Any?>,
    ): EmailContent {
        val model: MutableMap<String, Any?> = mutableMapOf(
            "heading" to heading,
            "intro" to intro,
            "ctaUrl" to (cta?.url ?: ""),
            "ctaLabel" to (cta?.label ?: ""),

            // Booking templates branch their payment-info block on this flag. When payments
            // are enabled the email shows "оплачено / refund-ready"; when disabled (Offline
            // Settlement Mode v1.3.0) it shows "оплата на месте". Threaded into the model so
            // any template can opt in via th:if without re-checking the flag in Kotlin.
            "paymentsEnabled" to paymentsFeatureFlag.isEnabled,

            // Footer (rendered by `_partials/legal_footer.mjml`)
            "manageUrl" to unsubscribeUrl,
            "manageLabel" to "Настроить уведомления",
            "reasonForReceipt" to "Это служебное письмо. Вы получили его, потому что у вас есть аккаунт на Qleex.",
            "legalEntityName" to legal.entityName,
            "legalEntityInn" to legal.entityInn,
            "legalEntityOgrn" to legal.entityOgrn,
            "legalEntityAddress" to legal.entityAddress,
            "supportEmail" to legal.supportEmail,
            "privacyUrl" to "https://qleex.com/legal/privacy",
            "termsUrl" to "https://qleex.com/legal/terms",
        )
        extras.forEach { (k, v) -> model[k] = v }

        return renderer.render(
            EmailTemplateRenderer.RenderInput(
                template = template,
                locale = locale,
                deliveryId = deliveryId,
                unsubscribeUrl = unsubscribeUrl,
                model = model,
            ),
        )
    }

    fun buildSms(type: DomainEventType, data: BookingNotificationData, role: RecipientRole): SmsContent? {
        val time = formatDateTime(data.startsAt, data.masterTimezone)
        val text = when (type) {
            DomainEventType.BOOKING_CONFIRMED -> {
                if (role == RecipientRole.CLIENT)
                    "Qleex: запись подтверждена. ${data.serviceName}, $time"
                else return null
            }
            DomainEventType.BOOKING_CANCELLED -> {
                val who = when (data.cancelledBy) {
                    CancelledBy.CLIENT -> "клиентом"
                    CancelledBy.MASTER -> "мастером"
                    CancelledBy.SYSTEM -> "системой"
                    null -> ""
                }
                "Qleex: запись отменена $who. ${data.serviceName}, $time"
            }
            DomainEventType.REMINDER_1H -> {
                if (role == RecipientRole.CLIENT)
                    "Qleex: через 1 час ${data.serviceName} у ${data.masterDisplayName}"
                else
                    "Qleex: через 1 час ${data.serviceName}, $time"
            }
            else -> return null
        }
        if (text.length > 160) {
            log.warn("SMS exceeds 160 chars ({} chars): eventType={}", text.length, type)
        }
        return SmsContent(text)
    }

    fun buildRescheduleSms(data: RescheduleEventData, role: RecipientRole): SmsContent? {
        val newTime = formatDateTime(data.newStartsAt, data.masterTimezone)
        val text = "Qleex: запись перенесена на $newTime. ${data.serviceName}"
        if (text.length > 160) {
            log.warn("SMS exceeds 160 chars ({} chars): reschedule", text.length)
        }
        return SmsContent(text)
    }

    fun formatDateTime(instant: Instant, timezone: String): String {
        val zone = try {
            ZoneId.of(timezone)
        } catch (_: Exception) {
            ZoneId.of("UTC")
        }
        return instant.atZone(zone).format(DATE_TIME_FORMATTER)
    }

    // Removed in PR-9 review: a homegrown `fun escapeHtml(text: String)` lived
    // here with zero callers AND missed the single-quote escape (`'` → `&#39;`).
    // Use Spring's `org.springframework.web.util.HtmlUtils.htmlEscape(...)` —
    // it covers `<`, `>`, `&`, `"`, AND `'` per RFC entity tables. Coexisting
    // weak helpers create a trap where the next user-content sink reaches for
    // the wrong one.

    companion object {
        private val DATE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    }
}
