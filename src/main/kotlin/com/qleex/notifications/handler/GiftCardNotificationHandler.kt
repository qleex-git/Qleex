package com.qleex.notifications.handler

import com.qleex.common.config.AppUrlProperties
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.GiftCardActivatedEventData
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.payments.PaymentDisplayFormatter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils
import tools.jackson.databind.ObjectMapper
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * PR-12 — first consumer of `GIFT_CARD_ACTIVATED`. Sends a single email to
 * the gift-card recipient (buyer already saw the payment-receipt email).
 *
 * Why a dedicated handler rather than extending [BookingEmailSmsNotificationHandler]:
 *  - GiftCardActivatedEventData carries `recipientEmail: String?` directly in
 *    the payload — no userId-based contact resolution needed.
 *  - The recipient may not be a registered Qleex user at the time of activation
 *    (gift cards work for anonymous receipt + later redemption).
 *  - The booking-handler's recipient/preference machinery doesn't apply here
 *    (no NotificationPreferenceService check — gift-card recipients can't
 *    have unsubscribed from a category they never opted into).
 *
 * Locale: defaults to Russian since the gift-card recipient may be unregistered
 * (no `User.preferredLanguage` to read). When the recipient turns out to be a
 * registered user later, the redeem-side flow uses their actual locale.
 *
 * No retry logic — this is a "fire and forget" notification. Failed sends log
 * at WARN; the buyer can resend the code via the original receipt email or via
 * the gift-card admin surface.
 */
@Component
class GiftCardNotificationHandler(
    private val lifecycleEmailService: LifecycleEmailService,
    private val appUrlProperties: AppUrlProperties,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(DomainEventType.GIFT_CARD_ACTIVATED)

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant preferred — kept for the interface contract.
    }

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        try {
            val data = objectMapper.readValue(payload, GiftCardActivatedEventData::class.java)
            val recipientEmail = data.recipientEmail?.trim()?.takeIf { it.isNotBlank() }
            if (recipientEmail == null) {
                meterRegistry.counter("notification.gift_card.skipped", "reason", "no_recipient_email").increment()
                return
            }

            val locale = DEFAULT_RECIPIENT_LOCALE
            val masterContextLine = if (data.masterName.isNullOrBlank()) {
                "Доступно у любого мастера на Qleex"
            } else {
                "Доступно у мастера ${data.masterName}"
            }
            val expiresAtDisplay = EXPIRES_FORMATTER.withZone(ZoneId.of("Europe/Moscow"))
                .format(data.expiresAt)
            val personalMessageHtml = data.message
                ?.takeIf { it.isNotBlank() }
                ?.let { HtmlUtils.htmlEscape(it).replace("\n", "<br>") }

            lifecycleEmailService.sendGiftCardActivated(
                to = recipientEmail,
                locale = locale,
                purchaserName = data.purchaserName?.trim()?.takeIf { it.isNotBlank() },
                masterContextLine = masterContextLine,
                amountDisplay = PaymentDisplayFormatter.formatRub(data.amountKopecks),
                code = data.code,
                expiresAtDisplay = expiresAtDisplay,
                personalMessageHtml = personalMessageHtml,
                catalogUrl = appUrlProperties.clientUrl("/catalog"),
            )
            meterRegistry.counter("notification.gift_card.sent").increment()
        } catch (e: Exception) {
            // Never throw out — outbox processor would mark + retry, but the
            // problem is recoverable only by ops (bad payload / SES blip).
            log.warn("GiftCardNotificationHandler: send FAILED for event={}: {}", aggregateId, e.message)
            meterRegistry.counter("notification.gift_card.failed").increment()
        }
    }

    companion object {
        private val DEFAULT_RECIPIENT_LOCALE: Locale = Locale.forLanguageTag("ru")
        // dd.MM.yyyy — same shape used by the booking templates' date display.
        private val EXPIRES_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }
}
