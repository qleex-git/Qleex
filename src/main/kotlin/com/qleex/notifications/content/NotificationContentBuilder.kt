package com.qleex.notifications.content

import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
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
import com.qleex.payments.PaymentsFeatureFlag
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant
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
    // Phase C3.1 — shared render + datetime pipeline. Defaulted nullable so
    // existing positional test fixtures stay compatible; the synthesised
    // lazy fallback preserves byte-for-byte behaviour.
    private val notificationRenderPipeline: NotificationRenderPipeline? = null,
    // Phase C3.2 — aftercare + recurring-series builders (engagement domain).
    private val engagementContentBuilder: EngagementContentBuilder? = null,
    // Phase C3.3 — reschedule (email + SMS).
    private val rescheduleContentBuilder: RescheduleContentBuilder? = null,
    // Phase C3.4 — abandoned-booking recovery.
    private val abandonedBookingContentBuilder: AbandonedBookingContentBuilder? = null,
    // Phase C3.5 — booking-reassigned (stylist swap, same time slot).
    private val bookingReassignedContentBuilder: BookingReassignedContentBuilder? = null,
    // Phase C3.6 — daily-summary morning digest (cron 07:00 master-local).
    private val dailySummaryContentBuilder: DailySummaryContentBuilder? = null,
    // Phase C3.7 — booking-family SMS composer.
    private val bookingSmsContentBuilder: BookingSmsContentBuilder? = null,
    // Phase C3.8 — booking-family email dispatcher (+ ICS attachment).
    private val bookingEmailContentBuilder: BookingEmailContentBuilder? = null,
) {
    private val log = LoggerFactory.getLogger(NotificationContentBuilder::class.java)

    private val pipeline: NotificationRenderPipeline by lazy {
        notificationRenderPipeline ?: NotificationRenderPipeline(
            renderer = renderer,
            legal = legal,
            paymentsFeatureFlag = paymentsFeatureFlag,
        )
    }

    private val engagement: EngagementContentBuilder by lazy {
        engagementContentBuilder ?: EngagementContentBuilder(pipeline)
    }

    private val reschedule: RescheduleContentBuilder by lazy {
        rescheduleContentBuilder ?: RescheduleContentBuilder(pipeline)
    }

    private val abandoned: AbandonedBookingContentBuilder by lazy {
        abandonedBookingContentBuilder ?: AbandonedBookingContentBuilder(pipeline)
    }

    private val reassigned: BookingReassignedContentBuilder by lazy {
        bookingReassignedContentBuilder ?: BookingReassignedContentBuilder(pipeline)
    }

    private val dailySummary: DailySummaryContentBuilder by lazy {
        dailySummaryContentBuilder ?: DailySummaryContentBuilder(pipeline)
    }

    private val bookingSms: BookingSmsContentBuilder by lazy {
        bookingSmsContentBuilder ?: BookingSmsContentBuilder(pipeline)
    }

    private val bookingEmail: BookingEmailContentBuilder by lazy {
        bookingEmailContentBuilder ?: BookingEmailContentBuilder(
            pipeline = pipeline,
            icsCalendarBuilder = icsCalendarBuilder,
            postboxProperties = postboxProperties,
            clock = clock,
        )
    }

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
        recipientEmail: String? = null,
    ): EmailContent? = bookingEmail.buildEmail(
        type, data, role, locale, deliveryId, unsubscribeUrl, cta, recipientEmail,
    )


    fun buildRescheduleEmail(
        data: RescheduleEventData,
        role: RecipientRole,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        cta: DeepLinkBuilder.EmailCta? = null,
    ): EmailContent = reschedule.buildRescheduleEmail(
        data, role, locale, deliveryId, unsubscribeUrl, cta,
    )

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
    ): EmailContent = engagement.buildAftercareEmail(data, locale, deliveryId, unsubscribeUrl, cta)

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
    ): EmailContent = engagement.buildRecurringSeriesCreatedEmail(
        data, locale, deliveryId, unsubscribeUrl, cta,
    )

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
    ): EmailContent? = engagement.buildRecurringSeriesCancelledEmail(
        data, locale, deliveryId, unsubscribeUrl, cta,
    )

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
        now: Instant,
    ): EmailContent? = dailySummary.buildDailySummaryEmail(
        data, locale, deliveryId, unsubscribeUrl, ctaUrl, now,
    )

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
    ): EmailContent = abandoned.buildAbandonedBookingRecoveryEmail(
        data, locale, deliveryId, unsubscribeUrl, ctaUrl,
    )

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
    ): EmailContent? = reassigned.buildBookingReassignedEmail(
        data, locale, deliveryId, unsubscribeUrl, ctaUrl,
    )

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
    // Phase C3.1 — model construction + render dispatch moved to NotificationRenderPipeline.
    private fun renderTransactional(
        template: String,
        locale: Locale,
        deliveryId: UUID,
        unsubscribeUrl: String,
        heading: String,
        intro: String,
        cta: DeepLinkBuilder.EmailCta?,
        extras: Map<String, Any?>,
        autoSubmittedKind: EmailTemplateRenderer.AutoSubmittedKind =
            EmailTemplateRenderer.AutoSubmittedKind.AUTO_REPLIED,
        attachments: List<EmailAttachment> = emptyList(),
    ): EmailContent = pipeline.renderTransactional(
        template = template,
        locale = locale,
        deliveryId = deliveryId,
        unsubscribeUrl = unsubscribeUrl,
        heading = heading,
        intro = intro,
        cta = cta,
        extras = extras,
        autoSubmittedKind = autoSubmittedKind,
        attachments = attachments,
    )

    fun buildSms(
        type: DomainEventType,
        data: BookingNotificationData,
        role: RecipientRole,
    ): SmsContent? = bookingSms.buildSms(type, data, role)

    fun buildRescheduleSms(data: RescheduleEventData, role: RecipientRole): SmsContent? =
        reschedule.buildRescheduleSms(data, role)

    fun formatDateTime(instant: Instant, timezone: String): String =
        pipeline.formatDateTime(instant, timezone)

    // Removed in PR-9 review: a homegrown `fun escapeHtml(text: String)` lived
    // here with zero callers AND missed the single-quote escape (`'` → `&#39;`).
    // Use Spring's `org.springframework.web.util.HtmlUtils.htmlEscape(...)` —
    // it covers `<`, `>`, `&`, `"`, AND `'` per RFC entity tables. Coexisting
    // weak helpers create a trap where the next user-content sink reaches for
    // the wrong one.

    // Phase C3.1 — DATE_TIME_FORMATTER moved to NotificationRenderPipeline.
}
