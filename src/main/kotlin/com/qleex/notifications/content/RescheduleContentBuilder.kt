package com.qleex.notifications.content

import com.qleex.common.outbox.RescheduleEventData
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.Locale
import java.util.UUID

/**
 * Phase C3.3 — extracted from NotificationContentBuilder 810-LoC monolith.
 *
 * Reschedule notifications — both email + SMS variants. Fires for BOTH
 * client + master recipients per
 * `BookingEmailSmsNotificationHandler.handleReschedule`. The master path
 * gets the dark-theme variant; the client path keeps the light theme.
 */
@Component
class RescheduleContentBuilder(private val pipeline: NotificationRenderPipeline) {

    private val log = LoggerFactory.getLogger(RescheduleContentBuilder::class.java)

    fun buildRescheduleEmail(
        data: RescheduleEventData,
        role: NotificationContentBuilder.RecipientRole,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
    ): EmailContent {
        val tz = data.masterTimezone
        val oldTime = pipeline.formatDateTime(data.oldStartsAt, tz)
        val newTime = pipeline.formatDateTime(data.newStartsAt, tz)

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "oldStartsAt" to oldTime,
            "newStartsAt" to newTime,
            "isClient" to (role == NotificationContentBuilder.RecipientRole.CLIENT),
            "masterDisplayName" to data.masterDisplayName,
        )

        // Master gets the dark-theme variant; client keeps light. The
        // `isClient` Var still ships in both templates as a forward-compat
        // hook in case routing logic ever changes.
        val template = if (role == NotificationContentBuilder.RecipientRole.CLIENT) {
            "booking-rescheduled"
        } else {
            "booking-rescheduled-master"
        }
        return pipeline.renderTransactional(
            template = template,
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "",
            intro = "",
            cta = cta,
            extras = extras,
        )
    }

    fun buildRescheduleSms(
        data: RescheduleEventData,
        @Suppress("UNUSED_PARAMETER") role: NotificationContentBuilder.RecipientRole,
    ): NotificationContentBuilder.SmsContent {
        val newTime = pipeline.formatDateTime(data.newStartsAt, data.masterTimezone)
        val text = "Qleex: запись перенесена на $newTime. ${data.serviceName}"
        if (text.length > 160) {
            log.warn("SMS exceeds 160 chars ({} chars): reschedule", text.length)
        }
        return NotificationContentBuilder.SmsContent(text)
    }
}
