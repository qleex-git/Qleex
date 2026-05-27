package com.qleex.notifications.content

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.calendar.IcsCalendarBuilder
import com.qleex.notifications.transport.EmailAttachment
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.payments.PaymentDisplayFormatter
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant
import java.util.Locale
import java.util.UUID

/**
 * Phase C3.8 — final cut of the NotificationContentBuilder split.
 *
 * Booking-family email dispatcher. Maps (DomainEventType, role) to a
 * fully-rendered EmailContent for the lifecycle events that fire from
 * the booking workflow: BOOKING_CREATED, BOOKING_CONFIRMED,
 * BOOKING_CANCELLED, BOOKING_COMPLETED/AUTO_COMPLETED, REMINDER_24H,
 * REVIEW_CREATED, BOOKING_NO_SHOW/AUTO_NO_SHOW. BOOKING_RESCHEDULED is
 * handled separately via [RescheduleContentBuilder].
 *
 * Owns the .ics calendar attachment policy: only BOOKING_CONFIRMED
 * → CLIENT recipients get an attached invite (master-side .ics
 * deferred — master gets the booking via dashboard). Pre-PR-19 events
 * lacking bookingId/endsAt ship without the attachment; calendar build
 * errors degrade gracefully (no attachment, email still sends).
 */
@Component
class BookingEmailContentBuilder(
    private val pipeline: NotificationRenderPipeline,
    // PR-19 — .ics calendar invite plumbing. Same default-nullable pattern
    // as the parent NotificationContentBuilder so test fixtures stay compat.
    private val icsCalendarBuilder: IcsCalendarBuilder? = null,
    private val postboxProperties: PostboxProperties? = null,
    private val clock: Clock? = null,
) {

    private val log = LoggerFactory.getLogger(BookingEmailContentBuilder::class.java)

    fun buildEmail(
        type: DomainEventType,
        data: BookingNotificationData,
        role: NotificationContentBuilder.RecipientRole,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
        // PR-19 review-fix HIGH-2: recipient email threaded through so the
        // .ics ATTENDEE line carries the actual address that the recipient's
        // calendar client matches against to render the RSVP / "Add to
        // Calendar" UI. With a sentinel value the inline CTA is broken on
        // every client. Optional; when null the .ics is built without an
        // ATTENDEE line — still better than a wrong sentinel.
        recipientEmail: String? = null,
    ): EmailContent? {
        val tz = data.masterTimezone
        val time = pipeline.formatDateTime(data.startsAt, tz)
        val price = PaymentDisplayFormatter.formatRub(data.priceKopecks)

        val template: String
        val heading: String
        val intro: String
        val extras = mutableMapOf<String, Any?>()

        when (type) {
            DomainEventType.BOOKING_CREATED -> {
                template = "booking-created"
                heading = ""
                intro = ""
                extras["serviceName"] = data.serviceName
                extras["clientDisplayName"] = (data.clientName ?: "Клиент")
                extras["startsAt"] = "$time · $price"
            }
            DomainEventType.BOOKING_CONFIRMED -> {
                template = "booking-confirmed"
                heading = ""
                intro = ""
                extras["serviceName"] = data.serviceName
                extras["masterDisplayName"] = data.masterDisplayName
                extras["startsAt"] = "$time · $price"
            }
            DomainEventType.BOOKING_CANCELLED -> {
                // 2026-05-22 split: handler routes cancellation to the OTHER
                // party (client cancelled → master gets email, master/system
                // cancelled → client). Master recipients get the dark theme
                // variant; client recipients keep light theme.
                template = if (role == NotificationContentBuilder.RecipientRole.CLIENT) {
                    "booking-cancelled"
                } else {
                    "booking-cancelled-master"
                }
                val by = when (data.cancelledBy) {
                    CancelledBy.CLIENT -> "клиентом"
                    CancelledBy.MASTER -> "мастером"
                    CancelledBy.SYSTEM -> "системой"
                    null -> ""
                }
                heading = ""
                intro = ""
                extras["cancelledByClient"] = (data.cancelledBy == CancelledBy.CLIENT)
                extras["cancelledByMaster"] = (data.cancelledBy == CancelledBy.MASTER)
                extras["cancelledBySystem"] = (data.cancelledBy == CancelledBy.SYSTEM)
                extras["cancelledByUnknown"] = (data.cancelledBy == null)
                extras["hasCancelReason"] = (data.cancelReason != null)
                extras["cancelReason"] = data.cancelReason ?: ""
                extras["serviceName"] = data.serviceName
                extras["startsAt"] = time
                extras["cancelledByText"] = "Отменено $by"
            }
            DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED -> {
                template = "booking-completed"
                heading = ""
                intro = ""
                extras["serviceName"] = data.serviceName
                extras["masterDisplayName"] = data.masterDisplayName
            }
            DomainEventType.BOOKING_RESCHEDULED -> return null // handled by RescheduleContentBuilder
            DomainEventType.REMINDER_24H -> {
                // 2026-05-22: split reminder-24h into client/master variants.
                // Client gets light theme + violet wordmark; master gets full
                // dark theme + "Qleex Master" pill mirroring master.qleex.com.
                template = if (role == NotificationContentBuilder.RecipientRole.CLIENT) {
                    "reminder-24h"
                } else {
                    "reminder-24h-master"
                }
                heading = ""
                intro = ""
                extras["isClient"] = (role == NotificationContentBuilder.RecipientRole.CLIENT)
                extras["serviceName"] = data.serviceName
                extras["startsAt"] = time
                extras["counterpartyLabel"] =
                    if (role == NotificationContentBuilder.RecipientRole.CLIENT) "Мастер" else "Клиент"
                extras["counterpartyDisplayName"] =
                    if (role == NotificationContentBuilder.RecipientRole.CLIENT) {
                        data.masterDisplayName
                    } else {
                        data.clientName ?: "Клиент"
                    }
            }
            DomainEventType.REVIEW_CREATED -> {
                template = "review-created"
                heading = ""
                intro = ""
                extras["serviceName"] = data.serviceName
                extras["clientDisplayName"] = (data.clientName ?: "Клиент")
                extras["ratingStars"] = "★★★★★"
                extras["reviewSnippet"] = "Откройте приложение, чтобы прочитать целиком."
            }
            // PR-9 — no-show client email. Same template for both manual + auto
            // (master-marked vs system-auto); copy is intentionally identical
            // because the client-facing impact is the same.
            DomainEventType.BOOKING_NO_SHOW, DomainEventType.AUTO_NO_SHOW -> {
                template = "booking-no-show"
                heading = ""
                intro = ""
                extras["isAuto"] = (type == DomainEventType.AUTO_NO_SHOW)
                extras["serviceName"] = data.serviceName
                extras["startsAt"] = time
                extras["counterpartyLabel"] = "Мастер"
                extras["counterpartyDisplayName"] = data.masterDisplayName
            }
            else -> return null
        }

        // PR-19 plan §8.7 — attach a .ics calendar invite to BOOKING_CONFIRMED
        // emails sent to the CLIENT. Master-side .ics deferred.
        val attachments = if (
            type == DomainEventType.BOOKING_CONFIRMED &&
            role == NotificationContentBuilder.RecipientRole.CLIENT
        ) {
            buildBookingIcsAttachment(data, locale, recipientEmail)
        } else {
            emptyList()
        }

        return pipeline.renderTransactional(
            template = template,
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = heading,
            intro = intro,
            cta = cta,
            extras = extras,
            attachments = attachments,
        )
    }

    /**
     * PR-19 — generate the booking-confirmed .ics calendar invite. Returns
     * an empty list when:
     *  - The IcsCalendarBuilder dep wasn't injected (test fixture path —
     *    callers without the builder skip the .ics silently rather than
     *    crashing).
     *  - The event payload lacks `bookingId` or `endsAt` (pre-PR-19
     *    publishers) — best-effort, ship the email without the attachment.
     *
     * Errors during .ics generation are caught and logged at WARN — the
     * email still goes out without the attachment, which degrades UX
     * gracefully (no calendar entry) rather than failing the whole send.
     */
    private fun buildBookingIcsAttachment(
        data: BookingNotificationData,
        locale: Locale,
        recipientEmail: String?,
    ): List<EmailAttachment> {
        val ics = icsCalendarBuilder ?: return emptyList()
        val props = postboxProperties ?: return emptyList()
        val clk = clock ?: Clock.systemUTC()
        val bookingId = data.bookingId ?: return emptyList()
        val endsAt = data.endsAt ?: return emptyList()

        return try {
            val isEn = locale.language == "en"
            val summaryText = if (isEn) {
                "${data.serviceName} with ${data.masterDisplayName}"
            } else {
                "${data.serviceName} — ${data.masterDisplayName}"
            }
            val bookingNumberLine = data.bookingNumber?.let {
                if (isEn) "\nBooking: $it" else "\nЗапись: $it"
            } ?: ""
            val descriptionText = if (isEn) {
                "Your booking is confirmed.$bookingNumberLine"
            } else {
                "Запись подтверждена.$bookingNumberLine"
            }
            val bytes = ics.buildBookingInvite(
                uid = bookingId,
                dtStart = data.startsAt,
                dtEnd = endsAt,
                dtStamp = Instant.now(clk),
                summary = summaryText,
                description = descriptionText,
                location = null,
                organizerEmail = props.defaultFromAddress,
                organizerName = props.defaultFromName,
                attendeeEmail = recipientEmail,
                sequence = 0,
            )
            val filename = "qleex-booking-$bookingId.ics"
            // METHOD=REQUEST in Content-Type lets recipient clients show the
            // inline "Add to Calendar" CTA.
            listOf(
                EmailAttachment(
                    filename = filename,
                    contentType = "text/calendar; charset=UTF-8; method=REQUEST",
                    bytes = bytes,
                ),
            )
        } catch (e: Exception) {
            log.warn(
                "ics_attachment: failed to build for bookingId={}: {}",
                bookingId,
                e.message,
            )
            emptyList()
        }
    }
}
