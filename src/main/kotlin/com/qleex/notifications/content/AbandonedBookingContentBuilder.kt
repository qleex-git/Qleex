package com.qleex.notifications.content

import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import org.springframework.stereotype.Component
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Phase C3.4 — extracted from NotificationContentBuilder 750-LoC monolith.
 *
 * Abandoned-booking recovery email — single-recipient (client) nudge sent
 * ~30 minutes after a user starts a booking flow but doesn't complete it.
 *
 * Scheduler-fired (cron-like), so the email carries the
 * `auto-generated` Auto-Submitted header per RFC 3834 §5 — distinct from
 * the booking-family events that fire from live user requests
 * (`auto-replied`).
 */
@Component
class AbandonedBookingContentBuilder(private val pipeline: NotificationRenderPipeline) {

    fun buildAbandonedBookingRecoveryEmail(
        data: AbandonedBookingRecoveryEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        ctaUrl: String,
    ): EmailContent {
        val isEn = locale.language == "en"
        // PR-16 review-fix HIGH-2: bad-timezone WARN lives in the handler
        // (handleAbandonedBookingRecovery) — that's the structural call that
        // also computes the CTA `?date=` param. The builder is the display-
        // only path; logging here would double the operator's signal per
        // bad event. The fallback to Europe/Moscow is silent here on purpose.
        val zone = runCatching { ZoneId.of(data.masterTimezone) }
            .getOrDefault(ZoneId.of("Europe/Moscow"))
        val displayFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(zone)
        val desiredStartDisplay = displayFormatter.format(data.desiredStart)

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "masterDisplayName" to data.masterName,
            "desiredStartDisplay" to desiredStartDisplay,
        )
        return pipeline.renderTransactional(
            template = "abandoned-booking-recovery",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "",
            intro = "",
            cta = DeepLinkBuilder.EmailCta(
                label = if (isEn) "Finish booking" else "Завершить бронь",
                url = ctaUrl,
            ),
            extras = extras,
            // PR-16 review-fix HIGH-1: scheduler-fired (sent ~30 min after the
            // user abandoned, no live request thread). RFC 3834 §5 mandates
            // auto-generated for cron-like mail; auto-replied is reserved for
            // direct response to a user action.
            autoSubmittedKind = EmailTemplateRenderer.AutoSubmittedKind.AUTO_GENERATED,
        )
    }
}
