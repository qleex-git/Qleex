package com.qleex.notifications.content

import com.qleex.retention.dto.RebookReminderEventData
import org.springframework.stereotype.Component
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Batch 3 Инкр.6 — win-back rebook-reminder email leg.
 *
 * Single-recipient (client) retention nudge sent by the automated rebook
 * engine (`com.qleex.retention`) to a lapsed client. Mirrors
 * [AbandonedBookingContentBuilder] — both are scheduler-fired retention emails,
 * so this carries the `auto-generated` Auto-Submitted header per RFC 3834 §5
 * (distinct from booking-family events that fire from a live user request,
 * which use `auto-replied`).
 *
 * `serviceName` / `nextSlotAt` are nullable on the event (the recommendation
 * may not pin a specific service or slot); both fall back to a neutral display
 * string so the InfoCard rows are never blank.
 */
@Component
class RebookReminderContentBuilder(private val pipeline: NotificationRenderPipeline) {

    fun buildRebookReminderEmail(
        data: RebookReminderEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        ctaUrl: String,
    ): EmailContent {
        val isEn = locale.language == "en"
        // Display-only formatting; bad-timezone fallback is silent here (the
        // handler owns the structural parse + any WARN). Mirrors
        // AbandonedBookingContentBuilder.
        val zone = runCatching { ZoneId.of(data.masterTimezone) }
            .getOrDefault(ZoneId.of("Europe/Moscow"))
        val displayFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(zone)
        val suggestedTimeDisplay = data.nextSlotAt?.let { displayFormatter.format(it) }
            ?: if (isEn) "A time that suits you" else "Удобное для вас время"
        val serviceNameDisplay = data.serviceName?.takeIf { it.isNotBlank() }
            ?: if (isEn) "Your usual service" else "Ваша услуга"

        val extras: Map<String, Any?> = mapOf(
            "serviceName" to serviceNameDisplay,
            "masterDisplayName" to data.masterDisplayName,
            "suggestedTimeDisplay" to suggestedTimeDisplay,
        )
        return pipeline.renderTransactional(
            template = "rebook-reminder",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "",
            intro = "",
            cta = DeepLinkBuilder.EmailCta(
                label = if (isEn) "Book again" else "Записаться снова",
                url = ctaUrl,
            ),
            extras = extras,
            // Scheduler-fired (daily cron, no live request thread). RFC 3834 §5.
            autoSubmittedKind = EmailTemplateRenderer.AutoSubmittedKind.AUTO_GENERATED,
        )
    }
}
