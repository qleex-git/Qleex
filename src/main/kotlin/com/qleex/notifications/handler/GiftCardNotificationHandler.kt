package com.qleex.notifications.handler

import com.qleex.common.config.AppUrlProperties
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.GiftCardActivatedEventData
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.transport.EmailFeatureFlag
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.payments.PaymentDisplayFormatter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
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
 * **Dedup** (PR-12 review-fix HIGH-4): outbox semantics are at-least-once on
 * JVM crash between handler completion and OutboxProcessingService commit.
 * `existsByOutboxEventIdAndChannel(aggregateId, EMAIL)` short-circuits the
 * replay so the recipient doesn't get the same code twice. The user-keyed
 * existsByOutboxEventIdAndChannelAndUserId variant doesn't apply — recipient
 * may be unregistered, no userId.
 *
 * **Feature flag** (PR-12 review-fix HIGH-2): `EmailFeatureFlag.isEnabled` is
 * checked at the handler level so events flagged off don't even acquire a
 * dedup row. The downstream EmailDeliveryService also gates globally; this
 * is the early-exit defence-in-depth.
 *
 * **XSS escape** (PR-12 review-fix HIGH-3): the buyer's free-form `message`
 * is passed RAW to LifecycleEmailService.sendGiftCardActivated; that method
 * does HtmlUtils.htmlEscape + newline→<br> internally. Keeps escape policy
 * co-located with the template that requires it (matches PR-9 aftercare
 * pattern after the same review found split-escape too easy to drift).
 *
 * Failed sends log at WARN; the buyer can resend the code via the original
 * receipt email or via the gift-card admin surface.
 */
@Component
class GiftCardNotificationHandler(
    private val lifecycleEmailService: LifecycleEmailService,
    private val appUrlProperties: AppUrlProperties,
    private val emailFeatureFlag: EmailFeatureFlag,
    private val deliveryRepository: NotificationDeliveryRepository,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(DomainEventType.GIFT_CARD_ACTIVATED)

    // The interface mandates the 2-arg `handle` (default 3-arg delegates to
    // 2-arg). OutboxProcessingService always calls the 3-arg variant
    // (verified at OutboxProcessingService:59), so the 2-arg path is
    // unreachable in production. Throw on the unreachable path so a future
    // caller-shape regression surfaces loudly instead of silently dropping
    // dedup + send.
    override fun handle(type: DomainEventType, payload: String) {
        throw UnsupportedOperationException(
            "GiftCardNotificationHandler requires aggregateId for dedup; " +
                "use the 3-arg handle(type, payload, aggregateId) variant.",
        )
    }

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        if (!emailFeatureFlag.isEnabled(DomainEventType.GIFT_CARD_ACTIVATED)) {
            meterRegistry.counter("notification.gift_card.skipped", "reason", "feature_flag_disabled").increment()
            return
        }
        if (deliveryRepository.existsByOutboxEventIdAndChannel(aggregateId, NotificationChannel.EMAIL)) {
            meterRegistry.counter("notification.gift_card.skipped", "reason", "dedup").increment()
            return
        }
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

            lifecycleEmailService.sendGiftCardActivated(
                to = recipientEmail,
                locale = locale,
                purchaserName = data.purchaserName?.trim()?.takeIf { it.isNotBlank() },
                masterContextLine = masterContextLine,
                amountDisplay = PaymentDisplayFormatter.formatRub(data.amountKopecks),
                code = data.code,
                expiresAtDisplay = expiresAtDisplay,
                personalMessage = data.message,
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
