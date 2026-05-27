package com.qleex.notifications.content

import com.qleex.common.outbox.DailySummaryEventData
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Phase C3.6 — extracted from NotificationContentBuilder.
 *
 * Daily-summary email — single-recipient (master) morning digest of
 * today's bookings. Cron-fired at 07:00 master-local; the auto-submitted
 * kind is AUTO_GENERATED per RFC 3834 §5 (no live request thread).
 *
 * Render-mode policy (preserved verbatim from PR-15):
 *  - `bookingCountText` + `firstBookingHint` use `[[${...}]]` text-node
 *    escape in the MJML template — DO NOT pre-escape here.
 *  - Per-row `bookings` map entries (serviceName, bookingNumber,
 *    clientLine) use `[(${...})]` raw render in the template, so they
 *    ARE server-side HtmlUtils.htmlEscape'd here.
 *
 * Mixing escape contexts on the same field produces silent XSS sinks
 * (raw with no server escape) or visible double-encoding bugs.
 */
@Component
class DailySummaryContentBuilder(private val pipeline: NotificationRenderPipeline) {

    private val log = LoggerFactory.getLogger(DailySummaryContentBuilder::class.java)

    fun buildDailySummaryEmail(
        data: DailySummaryEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        ctaUrl: String,
        // `now` injected so the snapshot test can fix it. The handler passes
        // Instant.now(clock); the production clock is the JVM clock. Without
        // this, the "first booking at" hint would flap on every CI run.
        now: Instant,
    ): EmailContent? {
        if (data.bookings.isEmpty()) return null
        val isEn = locale.language == "en"
        // PR-15 review-fix MED-2: log on invalid timezone so an operator sees
        // the corrupted master profile via grep instead of silently rendering
        // every digest in Moscow time. The DailySummaryScheduler already
        // filters bad timezones at line 78, so this branch should be
        // unreachable in production — the warn flags a real data bug.
        val zone = runCatching { ZoneId.of(data.masterTimezone) }.getOrElse {
            log.warn(
                "daily_summary: invalid timezone '{}' for master {}, falling back to Europe/Moscow",
                data.masterTimezone,
                data.masterId,
            )
            ZoneId.of("Europe/Moscow")
        }
        val timeFormatter = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)

        val bookingItems: List<Map<String, Any>> = data.bookings.map { b ->
            val time = timeFormatter.format(b.startsAt)
            val client = b.clientName?.takeIf { it.isNotBlank() }?.let { HtmlUtils.htmlEscape(it) }
                ?: if (isEn) "Client" else "Клиент"
            val request = b.clientRequest?.takeIf { it.isNotBlank() }?.let { HtmlUtils.htmlEscape(it) }
            val clientLine = if (request != null) "$client · $request" else client
            mapOf(
                "time" to time,
                "bookingNumber" to HtmlUtils.htmlEscape(b.bookingNumber),
                "serviceName" to HtmlUtils.htmlEscape(b.serviceName),
                "clientLine" to clientLine,
            )
        }

        // PR-15 review-fix MED-3: derive count from the iterated collection,
        // not the DTO's bookingCount field. Defends against payload drift
        // where bookings.size != bookingCount.
        val count = data.bookings.size
        val bookingCountText = if (isEn) {
            val noun = if (count == 1) "booking" else "bookings"
            "Today: $count $noun"
        } else {
            "Сегодня $count ${ruBookingsNoun(count)}"
        }

        val firstBookingHint = data.firstBookingStartsAt?.let { first ->
            val totalMinutes = Duration.between(now, first).toMinutes()
            // Past first booking (scheduler runs at 07:00 local; bookings
            // before 07:00 wouldn't be in the list, but defensively suppress
            // the hint if it would render a negative duration).
            if (totalMinutes < 0) return@let null
            // 2026-05-22: emails are checked infrequently, so a relative-time
            // hint goes stale by the time the recipient reads it. Show the
            // concrete local time instead.
            val concrete = timeFormatter.format(first)
            if (isEn) "First booking at $concrete" else "Первая запись в $concrete"
        }

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "bookingCountText" to bookingCountText,
            "firstBookingHint" to firstBookingHint,
            "bookings" to bookingItems,
            "masterName" to data.masterName,
        )

        return pipeline.renderTransactional(
            template = "daily-summary",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = "",
            intro = "",
            cta = DeepLinkBuilder.EmailCta(
                label = if (isEn) "Open today" else "Открыть сегодня",
                url = ctaUrl,
            ),
            extras = extras,
            // Cron-fired at 07:00 master-local with no live request thread.
            // RFC 3834 §5 → auto-generated.
            autoSubmittedKind = EmailTemplateRenderer.AutoSubmittedKind.AUTO_GENERATED,
        )
    }

    private fun ruBookingsNoun(count: Int): String {
        // Standard RU plural for "запись/записи/записей". Covers the realistic
        // 1..50 daily-summary range — anything higher is unlikely.
        val mod100 = count % 100
        if (mod100 in 11..14) return "записей"
        return when (count % 10) {
            1 -> "запись"
            2, 3, 4 -> "записи"
            else -> "записей"
        }
    }
}
