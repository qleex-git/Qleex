package com.qleex.notifications.content

import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.common.outbox.AftercareEventData
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

/**
 * Phase C3.2 — extracted from NotificationContentBuilder 940-LoC monolith.
 *
 * Engagement / lifecycle nudge emails — sent AFTER the booking-family
 * touchpoints. Three flavours of client-facing follow-up:
 *  - `aftercareInstructions` — master-authored care text post-service.
 *  - `recurringSeriesCreated` — confirmation that a regular booking
 *    cadence is now active.
 *  - `recurringSeriesCancelled` — series-stop notice with reason.
 *
 * All three share the engagement category (no payment context, no
 * counterparty alert) and the same client-only recipient profile.
 */
@Component
class EngagementContentBuilder(private val pipeline: NotificationRenderPipeline) {

    private val log = LoggerFactory.getLogger(EngagementContentBuilder::class.java)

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

        return pipeline.renderTransactional(
            template = "aftercare-instructions",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "",
            intro = "",
            cta = cta,
            extras = extras,
        )
    }

    fun buildRecurringSeriesCreatedEmail(
        data: RecurringSeriesEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
    ): EmailContent {
        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "masterDisplayName" to data.masterDisplayName,
            "intervalLabel" to formatIntervalLabel(data.intervalWeeks, locale),
            "dayOfWeekLabel" to formatDayOfWeekLabel(data.dayOfWeek, locale),
            "preferredTime" to data.preferredTime,
        )
        return pipeline.renderTransactional(
            template = "recurring-series-created",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "",
            intro = "",
            cta = cta,
            extras = extras,
        )
    }

    fun buildRecurringSeriesCancelledEmail(
        data: RecurringSeriesEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
    ): EmailContent? {
        val reason = data.cancellationReason ?: return null
        val reasonText = formatCancellationReason(reason, data, locale) ?: return null

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "masterDisplayName" to data.masterDisplayName,
            "reasonText" to reasonText,
        )
        return pipeline.renderTransactional(
            template = "recurring-series-cancelled",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "",
            intro = "",
            cta = cta,
            extras = extras,
        )
    }

    private fun formatIntervalLabel(intervalWeeks: Int, locale: Locale): String {
        if (locale.language == "en") {
            return if (intervalWeeks == 1) "Weekly" else "Every $intervalWeeks weeks"
        }
        // RU plural — domain max is 4 (RecurringBookingService:70 enforces
        // intervalWeeks in 1..4). The 5+ genitive branch is unreachable
        // today but kept for safety in case the domain constraint is ever
        // relaxed without updating this method.
        val noun = when {
            intervalWeeks == 1 -> "неделя"
            intervalWeeks in 2..4 -> "недели"
            else -> "недель"
        }
        return if (intervalWeeks == 1) "Каждую неделю" else "Каждые $intervalWeeks $noun"
    }

    private fun formatDayOfWeekLabel(dayOfWeekRaw: String, locale: Locale): String {
        val dow = runCatching { DayOfWeek.valueOf(dayOfWeekRaw.uppercase()) }.getOrNull()
            ?: return dayOfWeekRaw
        return dow.getDisplayName(TextStyle.FULL_STANDALONE, locale)
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }

    private fun formatCancellationReason(
        reason: SeriesCancellationReason,
        data: RecurringSeriesEventData,
        locale: Locale,
    ): String? {
        // PR-14 review-fix HIGH-1 — share the suppression policy with the TG
        // channel (NotificationService.notifyRecurringSeriesCancelled) via
        // SeriesCancellationReason.SUPPRESSED_REASONS. The set is the single
        // source of truth: adding a new "no notification" reason lands in one
        // place and both channels honour it.
        if (reason in SeriesCancellationReason.SUPPRESSED_REASONS) return null
        val isEn = locale.language == "en"
        return when (reason) {
            SeriesCancellationReason.MASTER_REQUEST ->
                if (isEn) "${data.masterDisplayName} cancelled the series."
                else "Мастер ${data.masterDisplayName} отменил вашу регулярную запись."
            SeriesCancellationReason.MASTER_INACTIVE ->
                if (isEn) "${data.masterDisplayName} paused work — the series is on hold."
                else "Мастер ${data.masterDisplayName} приостановил работу."
            SeriesCancellationReason.SERVICE_INACTIVE ->
                if (isEn) "The service \"${data.serviceName}\" is no longer offered."
                else "Услуга «${data.serviceName}» больше недоступна."
            SeriesCancellationReason.NO_SHOW_POLICY ->
                if (isEn) "The series was cancelled due to repeated no-shows."
                else "Серия отменена из-за частых неявок."
            SeriesCancellationReason.UNGENERATABLE ->
                if (isEn) "The master's schedule changed and we could not keep generating bookings."
                else "Не удалось создать записи — расписание мастера изменилось."
            else -> {
                log.warn("formatCancellationReason: unhandled reason={}, skipping email render", reason)
                null
            }
        }
    }
}
