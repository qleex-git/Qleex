package com.qleex.notifications.content

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import com.qleex.common.outbox.AftercareEventData
import com.qleex.common.outbox.BookingReassignedEventData
import com.qleex.common.outbox.DailySummaryEventData
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.notifications.calendar.IcsCalendarBuilder
import com.qleex.notifications.transport.EmailAttachment
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.payments.PaymentDisplayFormatter
import com.qleex.payments.PaymentsFeatureFlag
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.web.util.HtmlUtils
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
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
    // PR-19 — used to attach the .ics calendar invite on booking-confirmed
    // emails (plan §8.7). Null-safe in test fixtures via the default-value
    // shim below; production wires the real instance.
    private val icsCalendarBuilder: IcsCalendarBuilder? = null,
    private val postboxProperties: PostboxProperties? = null,
    private val clock: java.time.Clock? = null,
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
        // PR-19 review-fix HIGH-2: recipient email threaded through so the
        // .ics ATTENDEE line carries the actual address that the
        // recipient's calendar client matches against to render the
        // RSVP / "Add to Calendar" UI. With a sentinel value the inline
        // CTA is broken on every client. Optional for backward-compat
        // (test fixtures, legacy callers); when null the .ics is built
        // without an ATTENDEE line — still better than a wrong sentinel.
        recipientEmail: String? = null,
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
                heading = "У вас новая бронь"
                intro = "Клиент только что забронировал у вас услугу. Загляните в расписание, чтобы быть в курсе. Хорошего дня и плодотворной работы!"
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
                val reasonSuffix = data.cancelReason?.let { " Причина: $it." } ?: ""
                heading = "Бронь отменена"
                intro = when (data.cancelledBy) {
                    CancelledBy.CLIENT ->
                        "Вы отменили бронь.$reasonSuffix Если планы изменятся, расписание мастера всегда открыто."
                    CancelledBy.MASTER ->
                        "К сожалению, мастер отменил вашу бронь.$reasonSuffix Найдём другое время в один клик — мы рядом."
                    CancelledBy.SYSTEM ->
                        "Бронь отменена системой.$reasonSuffix Если это ошибка — напишите в поддержку, разберёмся."
                    null ->
                        "Бронь отменена.$reasonSuffix"
                }
                extras["serviceName"] = data.serviceName
                extras["startsAt"] = time
                extras["cancelledByText"] = "Отменено $by"
            }
            DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED -> {
                template = "booking-completed"
                heading = "Спасибо за визит"
                intro = "Надеемся, всё прошло замечательно. Поделитесь впечатлениями — это очень помогает мастеру и другим клиентам. До встречи в следующий раз!"
                extras["serviceName"] = data.serviceName
                extras["masterDisplayName"] = data.masterDisplayName
            }
            DomainEventType.BOOKING_RESCHEDULED -> return null // handled by buildRescheduleEmail
            DomainEventType.REMINDER_24H -> {
                template = "reminder-24h"
                heading = "До встречи осталось совсем чуть-чуть"
                intro = if (role == RecipientRole.CLIENT) {
                    "Напоминаем: через 24 часа вас ждёт мастер. Всё будет готово к вашему приходу! Хорошего дня — встречаемся завтра."
                } else {
                    "Напоминаем: через 24 часа у вас бронь. Расписание готово, всё на своих местах. Хорошего дня — до встречи с клиентом."
                }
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
                heading = "Клиент оставил отзыв"
                intro = "Это всегда приятно — узнавать, что клиент написал о вашей работе за услугу ${data.serviceName}. Загляните в приложение и при желании ответьте. Хорошего дня!"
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
                heading = "Бронь зафиксирована как неявка"
                intro = if (type == DomainEventType.AUTO_NO_SHOW) {
                    "Бронь автоматически закрыта со статусом «неявка». " +
                        "Если это ошибка, свяжитесь с мастером — мы поможем разобраться."
                } else {
                    "Мастер отметил бронь как неявку. " +
                        "Если это ошибка, напишите мастеру — мы рядом, чтобы помочь."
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

        // PR-19 plan §8.7 — attach a .ics calendar invite to BOOKING_CONFIRMED
        // emails sent to the CLIENT. Master-side .ics deferred (master gets
        // the booking via their dashboard, not via personal calendar).
        // Skipped on legacy events where the publisher didn't enrich
        // bookingId / endsAt — those emails ship without the attachment
        // rather than blocking the email entirely.
        val attachments = if (
            type == DomainEventType.BOOKING_CONFIRMED &&
            role == RecipientRole.CLIENT
        ) {
            buildBookingIcsAttachment(data, locale, recipientEmail)
        } else {
            emptyList()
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
            attachments = attachments,
        )
    }

    /**
     * PR-19 — generate the booking-confirmed .ics calendar invite. Returns
     * an empty list when:
     *  - The IcsCalendarBuilder dep wasn't injected (test fixture path —
     *    callers using the constructor without the builder skip the .ics
     *    silently rather than crashing).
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
        val clk = clock ?: java.time.Clock.systemUTC()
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
                dtStamp = java.time.Instant.now(clk),
                summary = summaryText,
                description = descriptionText,
                location = null,
                organizerEmail = props.defaultFromAddress,
                organizerName = props.defaultFromName,
                // PR-19 review-fix HIGH-2: pass the actual recipient
                // address so calendar clients can match ATTENDEE against
                // the recipient's authenticated inbox and render the
                // inline RSVP / "Add to Calendar" UI. Null-safe — the
                // builder skips the ATTENDEE line when null, which is
                // strictly better than the prior sentinel that silently
                // broke the inline CTA on every client.
                attendeeEmail = recipientEmail,
                sequence = 0,
            )
            // .ics filename — keep ASCII-only for cross-client compat.
            val filename = "qleex-booking-$bookingId.ics"
            // METHOD=REQUEST in Content-Type lets recipient clients show the
            // inline "Add to Calendar" CTA. Without it, clients show a
            // generic "Open file" link.
            listOf(
                EmailAttachment(
                    filename = filename,
                    contentType = "text/calendar; charset=UTF-8; method=REQUEST",
                    bytes = bytes,
                ),
            )
        } catch (e: Exception) {
            // Don't fail the email send because the calendar attachment
            // failed — the email body still has the booking details.
            log.warn(
                "ics_attachment: failed to build for bookingId={}: {}",
                bookingId,
                e.message,
            )
            emptyList()
        }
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

        val intro = if (role == RecipientRole.CLIENT) {
            "Бронь перенесена — обратите внимание на новое время. Мастер ${data.masterDisplayName} уже в курсе. " +
                "Если что-то не подходит, расписание всегда открыто для переноса. Хорошего дня!"
        } else {
            "Время брони изменилось — расписание обновлено. Хорошего дня!"
        }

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
            heading = "Время вашей брони изменилось",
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
            heading = "Спасибо за визит — несколько советов по уходу",
            intro = "Мастер ${data.masterName} оставил для вас рекомендации, чтобы результат радовал как можно дольше. Уделите минуту — этого вполне достаточно. Заботьтесь о себе!",
            cta = cta,
            extras = extras,
        )
    }

    /**
     * Recurring-series-created email — single recipient (client). Plan §3 / PR-14.
     *
     * `intervalLabel` and `dayOfWeekLabel` are formatted server-side so the
     * MJML template stays a thin presentation layer. RU/EN copy mirrors the
     * inline TG strings used by `NotificationService` for consistency.
     */
    fun buildRecurringSeriesCreatedEmail(
        data: RecurringSeriesEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
    ): EmailContent {
        val isEn = locale.language == "en"
        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "masterDisplayName" to data.masterDisplayName,
            "intervalLabel" to formatIntervalLabel(data.intervalWeeks, locale),
            "dayOfWeekLabel" to formatDayOfWeekLabel(data.dayOfWeek, locale),
            "preferredTime" to data.preferredTime,
        )
        return renderTransactional(
            template = "recurring-series-created",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = if (isEn) "Your recurring booking is set up" else "Серия броней подтверждена",
            intro = if (isEn) {
                "All sessions of your recurring booking with ${data.masterDisplayName} are on the schedule. " +
                    "The master will be ready at each chosen time. If anything changes — cancelling any session is one click away. " +
                    "Best of luck with the new rhythm!"
            } else {
                "Все встречи серии у мастера ${data.masterDisplayName} в расписании. " +
                    "Мастер будет ждать вас в каждое выбранное время. Если что-то изменится — отменить любую встречу можно в один клик. " +
                    "Удачи в новом ритме!"
            },
            cta = cta,
            extras = extras,
        )
    }

    /**
     * Recurring-series-cancelled email — single recipient (client). Plan §3 / PR-14.
     *
     * Returns null on cancellation reasons that are NOT user-facing
     * (CLIENT_REQUEST: the client just did this themselves; NATURAL_EXPIRY:
     * the series finished as designed; SCHEDULE_CHANGED: handled separately
     * via per-booking reschedule flow). Mirrors the early-return policy in
     * `NotificationService.notifyRecurringSeriesCancelled` so the email leg
     * and the TG leg stay in sync — adding a new reason here without also
     * updating the TG handler will produce an unintended split.
     */
    fun buildRecurringSeriesCancelledEmail(
        data: RecurringSeriesEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
    ): EmailContent? {
        val reason = data.cancellationReason ?: return null
        val reasonText = formatCancellationReason(reason, data, locale) ?: return null

        val isEn = locale.language == "en"
        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "masterDisplayName" to data.masterDisplayName,
            "reasonText" to reasonText,
        )
        return renderTransactional(
            template = "recurring-series-cancelled",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = if (isEn) "Recurring booking ended" else "Серия броней завершена",
            intro = if (isEn) {
                "Your recurring booking series has ended and is no longer active. Whenever you'd like to come back or start a new series — we're always here. Have a great day!"
            } else {
                "Серия повторяющихся броней завершена. Если решите вернуться или начать новую — мы всегда здесь. Хорошего дня!"
            },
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
        // relaxed without updating this method. PR-14 review-fix MED-2:
        // earlier "1..12" comment was inaccurate.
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
        // place and both channels honour it; adding a new "should notify"
        // reason requires copy branches in both consumers explicitly.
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
            // PR-14 review-fix MED-1: the SUPPRESSED set check above
            // guarantees we only reach here for reasons NOT in the explicit
            // when-branches. That is a developer error (new enum value with
            // no copy branch). Surface it via WARN log rather than silently
            // dropping the email.
            else -> {
                log.warn("formatCancellationReason: unhandled reason={}, skipping email render", reason)
                null
            }
        }
    }

    /**
     * Daily-summary email — single recipient (master). Plan §3 / PR-15.
     *
     * Lists today's bookings with time + service + client. Time is formatted
     * in the master's own timezone (passed via DailySummaryEventData.masterTimezone)
     * so a master in Vladivostok sees their morning schedule in local hours,
     * not Moscow. The "first booking in N hr/min" hint is computed against
     * the injected `now` instant — both are wall-clock instants so the math
     * is timezone-independent.
     *
     * Render-mode policy (subtle — PR-15 review-fix MED-1 documents
     * explicitly to prevent maintenance drift):
     *
     *  - `heading`, `intro`, `bookingCountText`, `firstBookingHint` are
     *    inserted RAW into the model; the MJML template uses `[[${...}]]`
     *    (Thymeleaf text-node escape) for these, so any HTML special chars
     *    are encoded by the template. DO NOT pre-escape these here — would
     *    double-encode (`&amp;lt;` instead of `&lt;`).
     *
     *  - Per-row `bookings` map entries (serviceName, bookingNumber,
     *    clientLine) ARE pre-escaped here via `HtmlUtils.htmlEscape`
     *    because the template uses `[(${...})]` (Thymeleaf RAW) for those
     *    rows. The aftercare-instructions template follows the same
     *    server-escape + template-raw pattern.
     *
     * Adding a new template field? Pick ONE policy and document it. Mixing
     * raw + escaped in the same model produces silent XSS sinks (raw field
     * with no server escape) or visible double-encoding bugs.
     *
     * Returns null on empty bookings list (defence — the scheduler already
     * early-returns in this case, so this is belt-and-braces).
     */
    fun buildDailySummaryEmail(
        data: DailySummaryEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        ctaUrl: String,
        // PR-15 — `now` injected so the snapshot test can fix it. The handler
        // passes Instant.now(clock); the production clock is the JVM clock.
        // Without this the "first booking in N hr/min" hint would be a
        // moving target and snapshot tests would flap on every CI run.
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
        // where bookings.size != bookingCount (e.g. test fixture bug, future
        // partial-serialization, schema migration).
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
            if (isEn) {
                when {
                    totalMinutes < 60 -> "First booking in $totalMinutes min"
                    else -> "First booking in ${totalMinutes / 60}h ${totalMinutes % 60}min"
                }
            } else {
                when {
                    totalMinutes < 60 -> "Первая запись через $totalMinutes мин"
                    else -> "Первая запись через ${totalMinutes / 60}ч ${totalMinutes % 60}мин"
                }
            }
        }

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "bookingCountText" to bookingCountText,
            "firstBookingHint" to firstBookingHint,
            "bookings" to bookingItems,
        )

        // heading uses the raw masterName because the template renders it
        // via `[[${heading}]]` (Thymeleaf text-node escape). The per-row
        // bookings map is the only model branch that uses raw render
        // `[(${...})]`, and ONLY those fields are escaped server-side. Mixing
        // the two would double-encode (e.g. `&amp;lt;` instead of `&lt;`).
        return renderTransactional(
            template = "daily-summary",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = if (isEn) "Good morning, ${data.masterName}!" else "Доброе утро, ${data.masterName}!",
            intro = if (isEn) {
                "Here is your schedule for today."
            } else {
                "Вот расписание на сегодня."
            },
            cta = DeepLinkBuilder.EmailCta(
                label = if (isEn) "Open today" else "Открыть сегодня",
                url = ctaUrl,
            ),
            extras = extras,
            // PR-16 review-fix HIGH-1 (also fixes PR-15 daily-summary which
            // shipped with the same wrong header value): cron-fired at 07:00
            // master-local with no live request thread. RFC 3834 §5 →
            // auto-generated.
            autoSubmittedKind = EmailTemplateRenderer.AutoSubmittedKind.AUTO_GENERATED,
        )
    }

    /**
     * Abandoned-booking-recovery email — single recipient (client). Plan §3 / PR-16.
     *
     * Time-sensitive retention email — sent ~30 minutes after the client
     * abandoned the booking flow (BookingIntent.status=ACTIVE past cutoff).
     * The slot is still available at send time per the scheduler's
     * lightweight overlap check, but may not be by the time the user reads.
     *
     * Recipient is the client (data.clientId IS User.id per
     * AbandonedBookingScheduler.kt:90). Daily cap (3 per local date) is
     * enforced by the scheduler — this builder neither caps nor de-dupes.
     *
     * The free-form fields (serviceName, masterDisplayName) come from the
     * master's own profile data — operator-controlled at edit time, but
     * we still text-node-escape via the template (`[[${...}]]`) as
     * defence-in-depth. No raw render in this template, so server-side
     * escape is unnecessary.
     */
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
        val zone = runCatching { ZoneId.of(data.masterTimezone) }.getOrDefault(ZoneId.of("Europe/Moscow"))
        val displayFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(zone)
        val desiredStartDisplay = displayFormatter.format(data.desiredStart)

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "masterDisplayName" to data.masterName,
            "desiredStartDisplay" to desiredStartDisplay,
        )
        return renderTransactional(
            template = "abandoned-booking-recovery",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = if (isEn) "Your slot is still waiting" else "Ваш слот ещё ждёт вас",
            intro = if (isEn) {
                "You started booking ${data.serviceName} with ${data.masterName} but didn't finish. The slot is still open — tap the button below to lock it in. See you soon!"
            } else {
                "Вы начинали бронировать «${data.serviceName}» у мастера ${data.masterName}, но не закончили. Слот всё ещё свободен — нажмите кнопку ниже, чтобы закрепить его за вами. До встречи!"
            },
            cta = DeepLinkBuilder.EmailCta(
                label = if (isEn) "Finish booking" else "Завершить запись",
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

    /**
     * Booking-reassigned email — single recipient (client). Plan §3 / PR-18.
     *
     * Distinguish from buildRescheduleEmail (TIME change for the same
     * stylist) — REASSIGNED is a STYLIST change at the same time slot in
     * the same salon. Booking.master (salon owner) and time stay the same;
     * only the named SalonMaster within the salon swaps.
     *
     * Returns null when the payload is from a pre-PR-18 publisher
     * (clientId / serviceName / startsAt absent — we can't render a
     * useful body) or when both old and new salon-master names are null
     * (a no-op reassign that the publisher shouldn't have produced — but
     * defence-in-depth so we don't ship an empty card).
     *
     * Render-mode policy: all model fields rendered via [[${...}]]
     * text-node escape — no raw render in this template, no server-side
     * pre-escape needed. The transitionLine ("Marina → Olga") is built
     * in Kotlin from operator-controlled SalonMaster.displayName values
     * which the template's text-node escape covers.
     */
    fun buildBookingReassignedEmail(
        data: BookingReassignedEventData,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        ctaUrl: String,
    ): EmailContent? {
        // Required fields for a coherent body. Pre-PR-18 events lack these
        // and the handler should also early-return, but defence-in-depth.
        // PR-18 review-fix MED-2: clientId in the gate so the builder is
        // self-defending if the handler ever loses its primary gate.
        if (data.clientId == null || data.serviceName == null || data.masterDisplayName == null ||
            data.masterTimezone == null || data.startsAt == null
        ) {
            return null
        }
        // Both names null = no transition to render. Shouldn't happen
        // (publisher gates on dto.salonMasterId having changed), but a
        // belt-and-braces null email here keeps the inbox clean if it does.
        if (data.oldSalonMasterName == null && data.newSalonMasterName == null) {
            return null
        }

        val isEn = locale.language == "en"
        val zone = runCatching { ZoneId.of(data.masterTimezone) }.getOrDefault(ZoneId.of("Europe/Moscow"))
        val displayFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(zone)
        val startsAtDisplay = displayFormatter.format(data.startsAt)

        val transitionLine = when {
            data.oldSalonMasterName != null && data.newSalonMasterName != null ->
                "${data.oldSalonMasterName} → ${data.newSalonMasterName}"
            data.newSalonMasterName != null ->
                // PR-18 review-fix MED-3: rephrased to avoid the genitive case
                // declension on the salon-master name. "Теперь у Ольга" was
                // grammatically wrong (требует "у Ольги"). SalonMaster.displayName
                // is a free-text field with no first/last name split, so
                // programmatic Russian declension is not feasible — restructure
                // to a label-form sentence that doesn't require any case at all.
                if (isEn) "New stylist: ${data.newSalonMasterName}"
                else "Новый мастер: ${data.newSalonMasterName}"
            data.oldSalonMasterName != null ->
                // PR-18 review-fix MED-3: rephrased to avoid the masculine-gender
                // verb agreement + instrumental case on the name. "Был Марина"
                // was doubly wrong (gender + case). Same label-form pattern.
                if (isEn) "Previous stylist: ${data.oldSalonMasterName} — now unassigned"
                else "Прежний мастер: ${data.oldSalonMasterName} — мастер пока не назначен"
            // PR-18 review-fix MED-4: error() instead of "" — both-names-null
            // is unreachable due to the guard above. If a future refactor
            // moves the guard, a silent empty render of the transition line
            // would ship a useless email; loud crash beats silent breakage.
            else -> error("unreachable: both salon-master names null — should have returned null at the guard above")
        }

        val extras: MutableMap<String, Any?> = mutableMapOf(
            "serviceName" to data.serviceName,
            "masterDisplayName" to data.masterDisplayName,
            "startsAtDisplay" to startsAtDisplay,
            "transitionLine" to transitionLine,
        )
        return renderTransactional(
            template = "booking-reassigned",
            locale = locale,
            deliveryId = deliveryId,
            unsubscribeUrl = unsubscribeUrl,
            heading = if (isEn) "Your booking has a new master" else "У вашей брони новый мастер",
            intro = if (isEn) {
                "${data.masterDisplayName} swapped the master on your booking. Your time and service stay the same. " +
                    "The new master is already in the loop and will be ready to meet you. Have a great day — see you soon!"
            } else {
                "Салон ${data.masterDisplayName} поменял мастера на вашей брони — время и услуга остаются прежними. " +
                    "Новый мастер уже в курсе и готов к встрече. Хорошего дня — увидимся скоро!"
            },
            cta = DeepLinkBuilder.EmailCta(
                label = if (isEn) "Open booking" else "Открыть бронь",
                url = ctaUrl,
            ),
            extras = extras,
            // BOOKING_REASSIGNED is fired in direct response to a salon
            // owner's action in the master UI — matches the standard
            // user-action-triggered pattern of every other booking-family
            // email. Default AUTO_REPLIED is correct.
        )
    }

    private fun ruBookingsNoun(count: Int): String {
        // Standard RU plural for "запись/записи/записей". Covers the realistic
        // 1..50 daily-summary range — anything higher is unlikely (a single
        // master rarely has 50 bookings/day) and would still produce a
        // grammatically-acceptable form via the genitive plural fallback.
        val mod100 = count % 100
        if (mod100 in 11..14) return "записей"
        return when (count % 10) {
            1 -> "запись"
            2, 3, 4 -> "записи"
            else -> "записей"
        }
    }

    /**
     * Common path: builds the renderer model with the role-aware copy + footer-common
     * values, calls the renderer, returns the result. Footer values are sourced from
     * [LegalProperties] so empty/blank fields render a degraded but legally-acceptable
     * footer pre-юрлицо registration.
     *
     * The "transactional" name distinguishes this from a future `renderMarketing` overload
     * that would supply the prominent unsubscribe block + Postbox `broadcast` config-set.
     *
     * [autoSubmittedKind] threads through to the `Auto-Submitted` header per RFC 3834. PR-16
     * review-fix HIGH-1: scheduler-fired emails (daily-summary, abandoned-booking-recovery,
     * future rebook-reminder) MUST pass `AUTO_GENERATED`. Default `AUTO_REPLIED` is correct
     * only for emails sent in direct response to a user action (booking confirm, OTP, etc.).
     * Misclassifying scheduler mail as `auto-replied` risks reputation damage and downstream
     * RFC-3834 loop-prevention rejecting the sending domain. Earlier versions of this helper
     * had no parameter and hardcoded `AUTO_REPLIED` via the renderer default — silently
     * mislabelling daily-summary (PR-15) and abandoned-booking-recovery (PR-16) until this
     * fix. New scheduler-driven builders MUST opt into AUTO_GENERATED at this seam.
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
        autoSubmittedKind: EmailTemplateRenderer.AutoSubmittedKind = EmailTemplateRenderer.AutoSubmittedKind.AUTO_REPLIED,
        // PR-19 — propagate attachments from caller (currently only
        // booking-confirmed for the .ics calendar invite). Empty list is
        // the default for everything else; PostboxRawMessageBuilder
        // switches to multipart/mixed only when the list is non-empty.
        attachments: List<EmailAttachment> = emptyList(),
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
            // `reasonForReceipt` auto-injected by EmailTemplateRenderer from
            // footer.reason.<PurposeCategory>; per-template (booking/engagement)
            // category mapping lives in PurposeCategory.TEMPLATE_CATEGORIES.
            // PR-32 §7.1.
            "legalEntityName" to legal.entityName,
            "legalEntityInn" to legal.entityInn,
            "legalEntityOgrn" to legal.entityOgrn,
            "legalEntityAddress" to legal.entityAddress,
            "supportEmail" to legal.supportEmail,
            "privacyUrl" to "https://qleex.com/legal/privacy",
            "termsUrl" to "https://qleex.com/legal/terms",
        )
        extras.forEach { (k, v) -> model[k] = v }

        val rendered = renderer.render(
            EmailTemplateRenderer.RenderInput(
                template = template,
                locale = locale,
                deliveryId = deliveryId,
                unsubscribeUrl = unsubscribeUrl,
                model = model,
                autoSubmittedKind = autoSubmittedKind,
            ),
        )
        // PR-19 — graft attachments onto the renderer output. The renderer
        // produces just the headers/body; the builder owns the attachment
        // policy (which template gets what attachment).
        return if (attachments.isEmpty()) rendered else rendered.copy(attachments = attachments)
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
