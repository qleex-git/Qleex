package com.qleex.notifications.handler

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import com.qleex.common.outbox.AftercareEventData
import com.qleex.common.outbox.BookingReassignedEventData
import com.qleex.common.outbox.DailySummaryEventData
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.consent.ConsentService
import com.qleex.notifications.contact.PiiMasker
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.notifications.content.EmailContent
import com.qleex.notifications.content.NotificationContentBuilder
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.delivery.SmsDeliveryService
import com.qleex.notifications.dispatch.NotificationDispatchService
import com.qleex.notifications.email.EmailFrequencyCap
import com.qleex.notifications.email.MarketingConsentGate
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.preferences.NotificationPreferenceService
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.transport.ConfigurationSetPicker
import com.qleex.notifications.transport.EmailFeatureFlag
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.notifications.unsubscribe.UnsubscribeTokenService
import com.qleex.retention.dto.RebookReminderEventData
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import io.sentry.Sentry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

@Component
class BookingEmailSmsNotificationHandler(
    private val deliveryRepository: NotificationDeliveryRepository,
    private val emailDeliveryService: EmailDeliveryService,
    private val smsDeliveryService: SmsDeliveryService,
    private val contentBuilder: NotificationContentBuilder,
    private val contactResolver: UserContactResolver,
    private val preferenceService: NotificationPreferenceService,
    private val userRepository: UserRepository,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
    private val deepLinkBuilder: DeepLinkBuilder,
    private val unsubscribeTokenService: UnsubscribeTokenService,
    private val emailFeatureFlag: EmailFeatureFlag,
    private val consentService: ConsentService,
    private val configurationSetPicker: ConfigurationSetPicker,
    private val postboxProperties: PostboxProperties,
    // PR-15 — used by handleDailySummary to compute "first booking in N min".
    // Injected (not Instant.now()) so tests can fix the wall-clock for
    // deterministic assertions.
    private val clock: Clock,
    // PR-21 — sliding-window per-user email frequency cap (plan §5.2).
    // Default-OFF via app.email.frequency-cap.enabled; security-class
    // events bypass the cap (see EmailFrequencyCap.SECURITY_EVENT_TYPES).
    private val emailFrequencyCap: EmailFrequencyCap,
    // PR-38 §7.4 — 38-ФЗ marketing-consent gate. Required for the 5
    // marketing event types (DAILY_SUMMARY, AFTERCARE_SENT,
    // ABANDONED_BOOKING_RECOVERY, REBOOK_REMINDER, BIRTHDAY_GREETING).
    private val marketingConsentGate: MarketingConsentGate,
    // Stage 5 — user-quiet-hours + per-event category opt-out enforcement.
    // Channel-on/off remains enforced via preferenceService.isChannelEnabled
    // (existing call at line ~453); dispatch adds quiet-hours + category
    // gating on top. Category-level opt-out is also enforced upstream at
    // the scheduler level for marketing events (AbandonedBookingScheduler,
    // BirthdayScheduler, DailySummaryScheduler, AftercareScheduler) — this
    // is defence-in-depth.
    private val notificationDispatchService: NotificationDispatchService,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(BookingEmailSmsNotificationHandler::class.java)

    override fun supportedTypes() = setOf(
        DomainEventType.BOOKING_CREATED,
        DomainEventType.BOOKING_CONFIRMED,
        DomainEventType.BOOKING_CANCELLED,
        DomainEventType.BOOKING_COMPLETED,
        DomainEventType.BOOKING_RESCHEDULED,
        DomainEventType.BOOKING_NO_SHOW,
        DomainEventType.AUTO_COMPLETED,
        DomainEventType.AUTO_NO_SHOW,
        DomainEventType.AFTERCARE_SENT,
        DomainEventType.REMINDER_24H,
        DomainEventType.REVIEW_CREATED,
        // PR-14 — recurring series (client-only email leg).
        DomainEventType.RECURRING_SERIES_CREATED,
        DomainEventType.RECURRING_SERIES_CANCELLED,
        // PR-15 — daily summary (master-only morning digest).
        DomainEventType.DAILY_SUMMARY,
        // PR-16 — abandoned booking recovery (client-only retention email).
        DomainEventType.ABANDONED_BOOKING_RECOVERY,
        // PR-18 — booking reassigned (client-only — salon owner who initiated
        // the action already knows; master-side variant deferred per plan §4).
        DomainEventType.BOOKING_REASSIGNED,
        // Batch 3 Инкр.6 — win-back rebook-reminder (client-only EMAIL leg).
        // Inbox/Telegram/push for this event are handled independently by
        // RebookNotificationHandler; the outbox fans every event to ALL
        // matching handlers, so both run.
        DomainEventType.REBOOK_REMINDER,
    )

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant is used
    }

    /**
     * F47: rendered content captured for persistence on the delivery row so a
     * retry can dispatch the same body. Sealed shape lets [deliverChannel]
     * route SMS vs EMAIL to the right downstream service without re-rendering.
     *
     * The Email variant wraps the full [EmailContent] (subject + htmlBody + plainBody +
     * previewText + headers). Persistence reads only subject/htmlBody/plainBody onto the
     * delivery row; the eight compliance headers + previewText are regenerated on retry
     * with sane defaults via `EmailDeliveryService.retrySend`.
     */
    sealed interface RenderedContent {
        data class Email(val content: EmailContent) : RenderedContent
        data class Sms(val text: String) : RenderedContent
    }

    /**
     * Dispatch contract: events whose payload is NOT [BookingNotificationData] MUST
     * be special-cased above the generic deserialise below. Adding a new event type
     * with a custom payload to [supportedTypes] without an early-return branch here
     * causes a runtime Jackson MismatchedInputException — caught by the outer
     * try/catch and silently logged, so the email never sends with no test signal.
     *
     * Current special-case payloads:
     *  - BOOKING_RESCHEDULED → RescheduleEventData
     *  - AFTERCARE_SENT      → AftercareEventData
     *
     * Future events (BOOKING_REASSIGNED with BookingReassignedEventData, etc.)
     * extend this if-chain; a `when (type)` dispatch table would also work but is
     * a separate refactor.
     */
    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        try {
            if (type == DomainEventType.BOOKING_RESCHEDULED) {
                handleReschedule(payload, aggregateId)
                return
            }
            if (type == DomainEventType.AFTERCARE_SENT) {
                handleAftercare(payload, aggregateId)
                return
            }
            if (type == DomainEventType.RECURRING_SERIES_CREATED ||
                type == DomainEventType.RECURRING_SERIES_CANCELLED
            ) {
                handleRecurringSeries(type, payload, aggregateId)
                return
            }
            if (type == DomainEventType.DAILY_SUMMARY) {
                handleDailySummary(payload, aggregateId)
                return
            }
            if (type == DomainEventType.ABANDONED_BOOKING_RECOVERY) {
                handleAbandonedBookingRecovery(payload, aggregateId)
                return
            }
            if (type == DomainEventType.BOOKING_REASSIGNED) {
                handleBookingReassigned(payload, aggregateId)
                return
            }
            if (type == DomainEventType.REBOOK_REMINDER) {
                handleRebookReminder(payload, aggregateId)
                return
            }
            val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
            // The CTA must deep-link to the BOOKING id, not aggregateId. Since
            // 97999e0f the 3-arg handler receives event.id (outbox event UUID) as
            // aggregateId; using it built /bookings?open=<eventId> which 404s in
            // every booking email. bookingId is guaranteed for BOOKING_* events;
            // skip (don't send a broken-link email) if it is somehow absent.
            val bookingId = data.bookingId
            if (bookingId == null) {
                log.warn("Booking notification {} has no bookingId; skipping (would 404 the CTA)", type)
                return
            }
            val recipients = resolveRecipients(type, data)
            for ((userId, role) in recipients) {
                val cta = deepLinkBuilder.bookingEmailCta(type, role, bookingId)
                processDelivery(aggregateId, userId, role, type.name) { channel, deliveryId, locale, unsubscribeUrl, recipientEmail ->
                    when (channel) {
                        NotificationChannel.EMAIL ->
                            // PR-19 review-fix HIGH-2: pass recipientEmail
                            // through so the .ics ATTENDEE line on
                            // booking-confirmed carries the actual recipient
                            // address — calendar clients match it against
                            // the recipient inbox to render the inline
                            // RSVP / "Add to Calendar" CTA.
                            contentBuilder.buildEmail(type, data, role, locale, deliveryId, unsubscribeUrl, cta, recipientEmail)
                                ?.let { RenderedContent.Email(it) }
                        NotificationChannel.SMS ->
                            contentBuilder.buildSms(type, data, role)?.let { c -> RenderedContent.Sms(c.text) }
                        else -> null
                    }
                }
            }
        } catch (e: Exception) {
            // M1 — best-effort by design (a rethrow would roll back the per-recipient dedup
            // rows while the email/SMS provider send already happened → double-send on retry),
            // but never silent: surface to metrics + Sentry so a handler bug (payload parse,
            // recipient resolution, content build) is visible instead of a silently-dropped
            // notification.
            log.error("Email/SMS handler failed for {} {}: {}", type, aggregateId, e.message, e)
            meterRegistry.counter("notification.handler.error", "handler", "emailSms", "eventType", type.name).increment()
            Sentry.captureException(e)
        }
    }

    /**
     * Aftercare email — single recipient (client), single template. Mirrors the
     * RESCHEDULE special-case ergonomics: a dedicated payload type so the
     * generic BookingNotificationData branch doesn't have to learn about
     * `aftercareContent` (free-form master input).
     */
    private fun handleAftercare(payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, AftercareEventData::class.java)
        val cta = deepLinkBuilder.bookingEmailCta(DomainEventType.AFTERCARE_SENT, RecipientRole.CLIENT, data.bookingId)
        processDelivery(aggregateId, data.clientId, RecipientRole.CLIENT, DomainEventType.AFTERCARE_SENT.name) { channel, deliveryId, locale, unsubscribeUrl, recipientEmail ->
            when (channel) {
                NotificationChannel.EMAIL ->
                    RenderedContent.Email(contentBuilder.buildAftercareEmail(data, locale, deliveryId, unsubscribeUrl, cta))
                // SMS aftercare would need careful copy-truncation of the master's free-form
                // content — out of scope for PR-9, defer until master demand surfaces.
                else -> null
            }
        }
    }

    /**
     * Recurring-series email — single recipient (client). Plan §3 / PR-14.
     *
     * Both CREATED and CANCELLED route here — they share the
     * [RecurringSeriesEventData] payload shape and the client-only recipient
     * model. The TG counterpart (`NotificationService.notifyRecurringSeriesCancelled`)
     * also notifies only the client; master-side variants are deferred to a
     * later batch (plan §4 master-side & multi-recipient).
     *
     * For CANCELLED, the content builder returns null on user-initiated /
     * naturally-expired reasons (CLIENT_REQUEST, NATURAL_EXPIRY,
     * SCHEDULE_CHANGED) — the renderFn null-shorts the email path so the
     * delivery row is never created. SMS variant deferred until master
     * demand surfaces.
     */
    /**
     * Daily-summary email — single recipient (master). Plan §3 / PR-15.
     *
     * `data.masterId` IS the User.id (per DailySummaryScheduler:121 —
     * `master.user.id`), not the MasterProfile.id, so it can flow directly
     * into [processDelivery] which expects a User.id. This is fortunate —
     * the same isn't true of every master-keyed event in the codebase.
     *
     * Pre-empty-bookings filter happens at the scheduler (DailySummaryScheduler:100),
     * but [NotificationContentBuilder.buildDailySummaryEmail] also returns
     * null on empty as defence-in-depth — the renderFn null-shorts via
     * `?.let { RenderedContent.Email(it) }` so no delivery row is created
     * if the list ever arrives empty.
     */
    private fun handleDailySummary(payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, DailySummaryEventData::class.java)
        // PR-15 review-fix HIGH-2: pass SuppressionCategory.DAILY_SUMMARY so
        // the List-Unsubscribe token in the footer creates the right opt-out
        // row. The default REBOOK_REMINDERS would silently set the wrong
        // category and DailySummaryScheduler.kt:90 would keep publishing.
        processDelivery(aggregateId, data.masterId, RecipientRole.MASTER, DomainEventType.DAILY_SUMMARY.name, SuppressionCategory.DAILY_SUMMARY) { channel, deliveryId, locale, unsubscribeUrl, recipientEmail ->
            when (channel) {
                NotificationChannel.EMAIL -> {
                    val ctaUrl = deepLinkBuilder.masterBookingsForDay(data.date)
                    contentBuilder.buildDailySummaryEmail(data, locale, deliveryId, unsubscribeUrl, ctaUrl, Instant.now(clock))
                        ?.let { RenderedContent.Email(it) }
                }
                // SMS daily-summary deferred — copy budget too tight to fit a
                // useful schedule into 70-160 chars without truncation that
                // hides bookings. Master-side push handles urgent surfaces.
                else -> null
            }
        }
    }

    /**
     * Abandoned-booking-recovery email — single recipient (client). Plan §3 / PR-16.
     *
     * `data.clientId` IS User.id (per AbandonedBookingScheduler.kt:90 —
     * `intent.client.id`), so it can flow directly into [processDelivery]
     * which expects a User.id.
     *
     * Suppression category passed explicitly per PR-15 review-fix HIGH-2:
     * SuppressionCategory.ABANDONED_BOOKING is the dedicated category for
     * this email family (the scheduler also checks it at
     * AbandonedBookingScheduler.kt:63). Without the explicit pass-through
     * the unsubscribe footer would create a REBOOK_REMINDERS opt-out and
     * the user would keep getting recovery emails despite clicking
     * unsubscribe (RFC 8058 violation).
     *
     * The CTA carries `?source=recovery` so analytics can attribute the
     * landing → booking conversion to the recovery email vs the
     * waitlist-slot-available email vs organic discovery.
     */
    /**
     * Booking-reassigned email — single recipient (client). Plan §3 / PR-18.
     *
     * Pre-PR-18 events lack the enriched payload fields and the content
     * builder returns null on missing clientId / serviceName / startsAt.
     * The renderFn null-shorts via `?.let` so no delivery row is created
     * for those legacy events — they stay TG-only as they always were.
     *
     * Default suppression category (REBOOK_REMINDERS placeholder) — same
     * as the rest of the booking-family transactional emails. There's no
     * dedicated `BOOKING_REASSIGNED` SuppressionCategory; reassign is rare
     * enough that lumping with the other booking-lifecycle suppression
     * is acceptable v1.
     */
    private fun handleBookingReassigned(payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, BookingReassignedEventData::class.java)
        val clientId = data.clientId ?: return // pre-PR-18 event, skip email leg
        processDelivery(aggregateId, clientId, RecipientRole.CLIENT, DomainEventType.BOOKING_REASSIGNED.name) { channel, deliveryId, locale, unsubscribeUrl, recipientEmail ->
            when (channel) {
                NotificationChannel.EMAIL -> {
                    // Reuse bookingEmailCta (the third arg is genuinely a
                    // bookingId here — not a seriesId-trap like PR-14
                    // surfaced for the recurring-series path).
                    val cta = deepLinkBuilder.bookingEmailCta(DomainEventType.BOOKING_REASSIGNED, RecipientRole.CLIENT, data.bookingId)
                    contentBuilder.buildBookingReassignedEmail(data, locale, deliveryId, unsubscribeUrl, cta.url)
                        ?.let { RenderedContent.Email(it) }
                }
                // SMS reassign deferred — copy budget too tight to convey
                // the stylist swap without ambiguity vs a reschedule.
                else -> null
            }
        }
    }

    private fun handleAbandonedBookingRecovery(payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, AbandonedBookingRecoveryEventData::class.java)
        // PR-16 review-fix HIGH-2: log on bad timezone HERE (not in the builder)
        // because this is the structurally-important parse — `desiredDate`
        // drives the CTA `?date=` param, which in turn pre-selects the slot
        // on the qleex-web booking page. A wrong fallback date silently lands
        // the user on an empty picker for the wrong day. The downstream
        // builder (which formats `desiredStartDisplay` for visual display
        // only) gets the same fallback ZoneId without re-parsing — single
        // log line per bad event, no duplication, single source of truth.
        val zone = runCatching { ZoneId.of(data.masterTimezone) }.getOrElse {
            log.warn(
                "abandoned_booking_recovery: invalid timezone '{}' for master {}, falling back to Europe/Moscow (?date= param + body display affected)",
                data.masterTimezone,
                data.masterId,
            )
            ZoneId.of("Europe/Moscow")
        }
        val desiredDate = data.desiredStart.atZone(zone).toLocalDate()
        processDelivery(aggregateId, data.clientId, RecipientRole.CLIENT, DomainEventType.ABANDONED_BOOKING_RECOVERY.name, SuppressionCategory.ABANDONED_BOOKING) { channel, deliveryId, locale, unsubscribeUrl, recipientEmail ->
            when (channel) {
                NotificationChannel.EMAIL -> {
                    val ctaUrl = deepLinkBuilder.abandonedBookingRecoveryLink(
                        masterProfileId = data.masterId,
                        slug = data.masterSlug,
                        date = desiredDate,
                        serviceId = data.serviceId,
                    )
                    RenderedContent.Email(
                        contentBuilder.buildAbandonedBookingRecoveryEmail(data, locale, deliveryId, unsubscribeUrl, ctaUrl),
                    )
                }
                // SMS recovery deferred — TG already covers the urgent
                // "complete your booking" nudge for users with chats; SMS
                // adds copy budget pressure (~70 chars usable after the
                // sender prefix and unsubscribe footer).
                else -> null
            }
        }
    }

    private fun handleRebookReminder(payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, RebookReminderEventData::class.java)
        // Recipient + CTA come straight off the event — the rebook engine
        // already resolved the next-slot deep link. REBOOK_REMINDERS is the
        // unsubscribe/suppression category; this eventType is also in
        // MarketingConsentGate (38-ФЗ), which processDelivery already enforces.
        processDelivery(aggregateId, data.clientId, RecipientRole.CLIENT, DomainEventType.REBOOK_REMINDER.name, SuppressionCategory.REBOOK_REMINDERS) { channel, deliveryId, locale, unsubscribeUrl, _ ->
            when (channel) {
                NotificationChannel.EMAIL -> RenderedContent.Email(
                    contentBuilder.buildRebookReminderEmail(data, locale, deliveryId, unsubscribeUrl, data.deepLinkUrl),
                )
                // SMS deferred — Telegram + push (RebookNotificationHandler)
                // already cover the win-back nudge; SMS adds copy-budget
                // pressure with no measurable lift.
                else -> null
            }
        }
    }

    private fun handleRecurringSeries(type: DomainEventType, payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, RecurringSeriesEventData::class.java)
        // PR-14 review-fix MED-3: CTA is built lazily inside the renderFn so
        // the early-exit paths in processDelivery / deliverChannel (no email
        // contact, preference disabled, feature flag off) don't pay the cost.
        // Matches the inner-loop CTA pattern in handleReschedule.
        // PR-14 review-fix HIGH-2: uses the dedicated recurringSeriesEmailCta
        // overload so the seriesId argument carries the correct semantic name.
        processDelivery(aggregateId, data.clientId, RecipientRole.CLIENT, type.name) { channel, deliveryId, locale, unsubscribeUrl, recipientEmail ->
            when (channel) {
                NotificationChannel.EMAIL -> {
                    val cta = deepLinkBuilder.recurringSeriesEmailCta(type, RecipientRole.CLIENT, data.seriesId)
                    when (type) {
                        DomainEventType.RECURRING_SERIES_CREATED ->
                            RenderedContent.Email(contentBuilder.buildRecurringSeriesCreatedEmail(data, locale, deliveryId, unsubscribeUrl, cta))
                        DomainEventType.RECURRING_SERIES_CANCELLED ->
                            contentBuilder.buildRecurringSeriesCancelledEmail(data, locale, deliveryId, unsubscribeUrl, cta)
                                ?.let { RenderedContent.Email(it) }
                        else -> null
                    }
                }
                else -> null
            }
        }
    }

    private fun handleReschedule(payload: String, aggregateId: UUID) {
        val data = objectMapper.readValue(payload, RescheduleEventData::class.java)
        val recipients = listOf(
            data.masterId to RecipientRole.MASTER,
            data.clientId to RecipientRole.CLIENT,
        )
        for ((userId, role) in recipients) {
            val cta = deepLinkBuilder.bookingEmailCta(DomainEventType.BOOKING_RESCHEDULED, role, data.newBookingId)
            processDelivery(aggregateId, userId, role, DomainEventType.BOOKING_RESCHEDULED.name) { channel, deliveryId, locale, unsubscribeUrl, recipientEmail ->
                when (channel) {
                    NotificationChannel.EMAIL ->
                        RenderedContent.Email(contentBuilder.buildRescheduleEmail(data, role, locale, deliveryId, unsubscribeUrl, cta))
                    NotificationChannel.SMS ->
                        contentBuilder.buildRescheduleSms(data, role)?.let { c -> RenderedContent.Sms(c.text) }
                    else -> null
                }
            }
        }
    }

    /**
     * Per-recipient orchestration: resolves contacts + preference + per-channel routing.
     * The [renderFn] signature carries the channel + per-send context (deliveryId, locale,
     * unsubscribeUrl) so the email path can build the renderer's full input bundle.
     *
     * [suppressionCategory] is the [SuppressionCategory] the `List-Unsubscribe` token will
     * suppress when clicked. Default `REBOOK_REMINDERS` is the placeholder used for
     * booking-family transactional emails (see the [deliverChannel] inline comment).
     * PR-15 review-fix HIGH-2: callers handling events with a dedicated
     * [SuppressionCategory] (e.g. `DAILY_SUMMARY`) MUST pass it explicitly so the
     * one-click unsubscribe sets the correct opt-out — otherwise the scheduler keeps
     * publishing because it checks a different category and the user never escapes the
     * email despite clicking unsubscribe (RFC 8058 violation).
     */
    private fun processDelivery(
        aggregateId: UUID,
        userId: UUID,
        role: RecipientRole,
        eventType: String,
        suppressionCategory: SuppressionCategory = SuppressionCategory.REBOOK_REMINDERS,
        // PR-19 review-fix HIGH-2: 5th arg = recipient email (the email
        // that the OutgoingEmail will go to). Threaded through so renderers
        // can use it for in-message personalisation that needs the
        // verified address — currently the .ics ATTENDEE line on
        // booking-confirmed (calendar clients match this against the
        // recipient inbox to render the inline RSVP UI). For SMS channel,
        // this is the verified phone number; the renderFn ignores it.
        renderFn: (NotificationChannel, UUID, Locale, String, String) -> RenderedContent?,
    ) {
        // PR-38 §7.4 — 38-ФЗ marketing-consent gate. Applied BEFORE
        // contact-resolution + delivery-row creation so a non-consenting
        // user for a marketing-class event leaves no trace except the
        // counter + structured log line emitted inside the gate. Order
        // matters: contact-resolution would hit user_auth_identities,
        // userRepository.findById hits the user row — both unnecessary
        // when we already know the send is blocked. Note: the gate
        // applies to BOTH email AND SMS — marketing-consent is per-user,
        // not per-channel.
        if (marketingConsentGate.isMarketing(eventType) &&
            !marketingConsentGate.mayReceiveMarketing(userId, eventType)
        ) {
            return
        }

        val contacts = contactResolver.resolveVerifiedContacts(userId)
        val user = userRepository.findById(userId).orElse(null) ?: return

        // Email
        if (contacts.email != null) {
            val enabled = preferenceService.isChannelEnabled(userId, NotificationChannel.EMAIL)
            deliverChannel(
                aggregateId = aggregateId,
                user = user,
                channel = NotificationChannel.EMAIL,
                eventType = eventType,
                recipient = contacts.email,
                enabled = enabled,
                maxAttempts = 5,
                suppressionCategory = suppressionCategory,
                renderFn = renderFn,
            )
        }

        // SMS
        if (contacts.phone != null) {
            val enabled = preferenceService.isChannelEnabled(userId, NotificationChannel.SMS)
            deliverChannel(
                aggregateId = aggregateId,
                user = user,
                channel = NotificationChannel.SMS,
                eventType = eventType,
                recipient = contacts.phone,
                enabled = enabled,
                maxAttempts = 3,
                suppressionCategory = suppressionCategory,
                renderFn = renderFn,
            )
        }
    }

    private fun deliverChannel(
        aggregateId: UUID,
        user: User,
        channel: NotificationChannel,
        eventType: String,
        recipient: String,
        enabled: Boolean,
        maxAttempts: Int,
        suppressionCategory: SuppressionCategory,
        // PR-19 review-fix HIGH-2: 5th arg = recipient email (the email
        // that the OutgoingEmail will go to). Threaded through so renderers
        // can use it for in-message personalisation that needs the
        // verified address — currently the .ics ATTENDEE line on
        // booking-confirmed (calendar clients match this against the
        // recipient inbox to render the inline RSVP UI). For SMS channel,
        // this is the verified phone number; the renderFn ignores it.
        renderFn: (NotificationChannel, UUID, Locale, String, String) -> RenderedContent?,
    ) {
        val userId = user.id!!

        // Idempotency check
        if (deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(aggregateId, channel, userId)) {
            log.debug("Delivery already exists, skipping: eventId={}, channel={}, userId={}", aggregateId, channel, userId)
            return
        }

        // Feature-flag gate (email only — SMS keeps existing path). Disabled categories
        // silently route to MockEmailProvider in non-prod via app.email.feature.enabled-categories.
        // In prod with the flag empty / missing, all email categories are blocked here so
        // SmtpEmailSender / Postbox is never reached during the staged rollout.
        if (channel == NotificationChannel.EMAIL && !emailFeatureFlag.isEnabled(eventType)) {
            log.debug("Email feature flag disabled for category={}, eventId={}", eventType, aggregateId)
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = aggregateId,
                    user = user,
                    channel = channel,
                    eventType = eventType,
                    recipient = recipient,
                    status = DeliveryStatus.SKIPPED,
                    maxAttempts = maxAttempts,
                ),
            )
            meterRegistry.counter("notification.delivery", "channel", channel.name, "eventType", eventType, "status", "SKIPPED_FLAG").increment()
            return
        }

        // Stage 5 cleanup — channel-on/off check folded into the dispatch
        // call below (algorithm step 1). The previous pre-flight `enabled`
        // guard issued the same `findByUserIdAndChannel` query that
        // `shouldDispatchPolicy` does internally, doubling the DB read
        // on every send AND introducing a sub-ms TOCTOU window where the
        // pre-flight and dispatch checks could diverge. Both `enabled`
        // param and the pre-flight `isChannelEnabled` lookup at the
        // caller site (processDelivery) are still there to keep the
        // existing call-site contract — passing `enabled=false` from
        // those caller-side metrics-tag paths is fine because dispatch
        // will produce the same DROP_CHANNEL_OFF result; we just stop
        // duplicating the write.
        if (!enabled) {
            // Pre-flight from processDelivery: caller already knew the
            // channel was off (used for the SKIPPED metric tag), so emit
            // the row + counter and short-circuit before the dispatch
            // call. Saves the dispatch lookup + counter increment for
            // the trivial channel-off path.
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = aggregateId,
                    user = user,
                    channel = channel,
                    eventType = eventType,
                    recipient = recipient,
                    status = DeliveryStatus.SKIPPED,
                    maxAttempts = maxAttempts,
                )
            )
            meterRegistry.counter("notification.delivery", "channel", channel.name, "eventType", eventType, "status", "SKIPPED").increment()
            return
        }

        // Stage 5 — quiet-hours + category opt-out gate. Channel-on/off
        // already passed (above). The classification below mirrors the
        // canonical NotificationType table (plan §STAGE 5):
        //  - T1 (isSuppressible=false): transactional booking + reassign +
        //    recurring-series-* — bypass quiet-hours & category.
        //  - T2 (isSuppressible=true, canSuppressByQuietHours=false): only
        //    REMINDER_24H — appointment reminder MUST NOT silently drop in
        //    quiet hours (reviewer iteration-1 HIGH: prevents no-shows).
        //  - T3 with explicit category: AFTERCARE_TIPS, DAILY_SUMMARY,
        //    ABANDONED_BOOKING, BIRTHDAY_MESSAGES, REBOOK_REMINDERS.
        //  - T3 channel-level-only: REVIEW_CREATED (no category yet —
        //    dispatchCategory=null prevents cross-contamination with
        //    REBOOK_REMINDERS, which is the unsubscribe-token default).
        //
        // NOTE: the `dispatchCategory` returned here is INDEPENDENT of
        // the `suppressionCategory` param threaded through processDelivery
        // (which drives the List-Unsubscribe token). The latter defaults
        // to REBOOK_REMINDERS as a placeholder for transactional bookings
        // that need an RFC 8058 header but have no real category bucket;
        // reusing it for dispatch gating would silently couple unrelated
        // event types to the rebook opt-out. Keep them separate.
        val (isSuppressible, canSuppressByQuietHours, dispatchCategory) = classifyForDispatch(eventType)
        val dispatchDecision = notificationDispatchService.shouldDispatchPolicy(
            userId = userId,
            channel = channel,
            isSuppressible = isSuppressible,
            canSuppressByQuietHours = canSuppressByQuietHours,
            suppressionCategory = dispatchCategory,
            typeLabel = eventType,
        )
        if (dispatchDecision != NotificationDispatchService.Decision.SEND) {
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = aggregateId,
                    user = user,
                    channel = channel,
                    eventType = eventType,
                    recipient = recipient,
                    status = DeliveryStatus.SKIPPED,
                    maxAttempts = maxAttempts,
                ),
            )
            meterRegistry.counter(
                "notification.delivery",
                "channel", channel.name,
                "eventType", eventType,
                "status", "SKIPPED_${dispatchDecision.name.removePrefix("DROP_")}",
            ).increment()
            return
        }

        // Pre-generate the delivery row's UUID so the renderer can use it for the
        // deterministic Message-ID + Postbox metadata tag. Persisted on save below.
        val deliveryId = UUID.randomUUID()

        val locale = user.preferredLanguage.toLocale()
        // Unsubscribe URL — caller-supplied [suppressionCategory] (default
        // REBOOK_REMINDERS for booking-family transactional emails — none of the
        // current SuppressionCategory values map cleanly to "transactional booking",
        // but we still want the List-Unsubscribe header for Gmail / Yandex Mail's
        // inbox button + RFC 8058 compliance; a future migration adds
        // TRANSACTIONAL_BOOKING). PR-15 review-fix HIGH-2: events with a
        // dedicated category (DAILY_SUMMARY) pass it explicitly via
        // processDelivery's parameter so the one-click unsubscribe actually
        // suppresses the email the user clicked.
        val unsubscribeUrl = if (channel == NotificationChannel.EMAIL) {
            "${postboxProperties.replyToAddress.substringAfter('@').let { "https://qleex.com" }}" +
                "/api/v1/public/notifications/unsubscribe?token=" +
                unsubscribeTokenService.issue(userId, suppressionCategory)
        } else {
            ""
        }

        // F47: render content first so we can persist it on the delivery row
        // alongside the send result. A transient failure here leaves both
        // status=PENDING and the rendered body on the row, which the retry
        // processor uses to re-dispatch the same content.
        val content = renderFn(channel, deliveryId, locale, unsubscribeUrl, recipient) ?: return

        // PR-21 plan §5.2 — sliding-window per-user email frequency cap.
        // Audit-R1 reorder: moved AFTER `renderFn` because tryAcquire
        // increments the ZSET via ZADD; if rendering had returned null
        // BEFORE this point (handler short-circuits on business logic),
        // the quota slot was consumed for a send that never happened
        // AND no delivery row was saved — outbox replay would then run
        // again (no idempotency-row to short-circuit) and burn a second
        // slot. Running tryAcquire AFTER the null-check pays a small
        // render cost on capped sends (Thymeleaf, cheap) in exchange for
        // an honest quota budget. Email channel only — SMS has its own
        // per-user throttle in SmsDeliveryService. Security-class events
        // (OTP, magic-link, password-changed, new-device-login, etc.)
        // bypass the cap inside tryAcquire.
        if (channel == NotificationChannel.EMAIL &&
            !emailFrequencyCap.tryAcquire(userId, eventType, deliveryId)
        ) {
            log.info("Email frequency cap rejected: eventType={} userId={}", eventType, userId)
            deliveryRepository.save(
                NotificationDelivery(
                    outboxEventId = aggregateId,
                    user = user,
                    channel = channel,
                    eventType = eventType,
                    recipient = recipient,
                    status = DeliveryStatus.SKIPPED,
                    maxAttempts = maxAttempts,
                ).also {
                    // PR-21 review-fix LOW-3: stamp the skip reason on the
                    // row so a support engineer querying
                    // `notification_deliveries WHERE status = 'SKIPPED'`
                    // can disambiguate from feature-flag and preference
                    // skips without cross-referencing metrics by timestamp.
                    it.errorMessage = "frequency_cap"
                },
            )
            meterRegistry.counter("notification.delivery", "channel", channel.name, "eventType", eventType, "status", "SKIPPED_FREQUENCY_CAP").increment()
            return
        }

        val delivery = NotificationDelivery(
            outboxEventId = aggregateId,
            user = user,
            channel = channel,
            eventType = eventType,
            recipient = recipient,
            maxAttempts = maxAttempts,
            id = deliveryId,
        )
        applyContent(delivery, content)

        val result = sendVia(channel, recipient, content, eventType, deliveryId, userId)

        when (result) {
            is DeliveryResult.Sent -> {
                delivery.status = DeliveryStatus.SENT
                delivery.providerMessageId = result.providerMessageId
                delivery.sentAt = Instant.now(clock)
                delivery.attempts = 1
            }
            is DeliveryResult.Failed -> {
                delivery.attempts = 1
                delivery.failureClass = result.failureClass
                delivery.errorMessage = result.message
                if (result.failureClass == FailureClass.PERMANENT || result.failureClass == FailureClass.INVALID_RECIPIENT) {
                    delivery.status = DeliveryStatus.FAILED
                    delivery.failedAt = Instant.now(clock)
                } else {
                    delivery.status = DeliveryStatus.PENDING
                    delivery.nextRetryAt = calculateNextRetry(1, clock)
                }
            }
        }

        deliveryRepository.save(delivery)
        // PR-39 §10.3 — log-line discipline for the render→send→webhook→engagement
        // pipeline: include `deliveryId` for cross-stage correlation; mask the
        // recipient via PiiMasker; NEVER inline a raw email literal in the
        // template. Adding fields here propagates through Loki/Grafana saved
        // queries — keep additions explicit and named.
        log.info(
            "notification.delivery: deliveryId={}, channel={}, eventType={}, userId={}, recipient={}, status={}",
            delivery.id, channel, eventType, userId, PiiMasker.maskRecipient(recipient), delivery.status,
        )
        meterRegistry.counter("notification.delivery", "channel", channel.name, "eventType", eventType, "status", delivery.status.name).increment()
    }

    private fun applyContent(delivery: NotificationDelivery, content: RenderedContent) {
        when (content) {
            is RenderedContent.Email -> {
                delivery.subject = content.content.subject
                delivery.htmlBody = content.content.htmlBody
                delivery.plainBody = content.content.plainBody
            }
            is RenderedContent.Sms -> {
                delivery.textBody = content.text
            }
        }
    }

    private fun sendVia(
        channel: NotificationChannel,
        recipient: String,
        content: RenderedContent,
        eventType: String,
        deliveryId: UUID,
        userId: UUID,
    ): DeliveryResult = when (channel) {
        NotificationChannel.EMAIL -> {
            val email = (content as RenderedContent.Email).content
            // Privacy gate: pick `transactional-tracked` config-set only when ANALYTICS
            // consent is FULL. Postbox emits Open / Click events to Logging only for the
            // tracked set, so a refactor that misses this conditional cannot accidentally
            // enable tracking — the consent gate is enforced at infrastructure level
            // (invariant 1 of the email plan). The logic itself lives in
            // [ConfigurationSetPicker] with a dedicated test (ConsentGateAtSendTimeTest)
            // so the invariant is discoverable, named, and reusable.
            val configurationSet = configurationSetPicker.forSend(userId)
            emailDeliveryService.send(
                OutgoingEmail(
                    deliveryId = deliveryId,
                    to = recipient,
                    from = "${postboxProperties.defaultFromName} <${postboxProperties.defaultFromAddress}>",
                    replyTo = postboxProperties.replyToAddress,
                    subject = email.subject,
                    htmlBody = email.htmlBody,
                    plainBody = email.plainBody,
                    headers = email.headers,
                    tags = mapOf(
                        "template" to (email.headers["X-Qleex-Template"] ?: "unknown"),
                        "locale" to (email.headers["X-Qleex-Locale"] ?: "ru"),
                        "deliveryId" to deliveryId.toString(),
                    ),
                    configurationSet = configurationSet,
                    // PR-19 — propagate the EmailContent.attachments
                    // (e.g. booking-confirmed gets a .ics calendar invite)
                    // through to the OutgoingEmail; PostboxRawMessageBuilder
                    // wraps them in multipart/mixed when present.
                    attachments = email.attachments,
                ),
                eventType,
            )
        }
        NotificationChannel.SMS -> {
            val sms = content as RenderedContent.Sms
            smsDeliveryService.send(recipient, sms.text, eventType)
        }
        else -> DeliveryResult.Failed(FailureClass.PERMANENT, "Unsupported channel: $channel")
    }

    private fun resolveRecipients(type: DomainEventType, data: BookingNotificationData): List<Pair<UUID, RecipientRole>> = when (type) {
        DomainEventType.BOOKING_CREATED -> listOf(data.masterId to RecipientRole.MASTER)
        DomainEventType.BOOKING_CONFIRMED -> listOf(data.clientId to RecipientRole.CLIENT)
        DomainEventType.BOOKING_CANCELLED -> {
            if (data.cancelledBy == CancelledBy.CLIENT)
                listOf(data.masterId to RecipientRole.MASTER)
            else
                listOf(data.clientId to RecipientRole.CLIENT)
        }
        DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED ->
            listOf(data.clientId to RecipientRole.CLIENT)
        // No-show (master-marked or system-auto). Client-only recipient.
        //  - BOOKING_NO_SHOW: master triggered the action — they already know. Skip.
        //  - AUTO_NO_SHOW: system follow-up; master sees it in the Telegram daily
        //    summary IF they have telegramMasterChatId set. Masters who authed via
        //    Phone/Email and never linked the bot get NO master-side notification —
        //    intentional gap, surfaces only after we have a master-pov template
        //    variant (plan §4 master-side variants). Email-only masters see the
        //    auto-close in their bookings list when they next open the app.
        DomainEventType.BOOKING_NO_SHOW, DomainEventType.AUTO_NO_SHOW ->
            listOf(data.clientId to RecipientRole.CLIENT)
        DomainEventType.REVIEW_CREATED -> listOf(data.masterId to RecipientRole.MASTER)
        DomainEventType.REMINDER_24H -> listOf(
            data.clientId to RecipientRole.CLIENT,
            data.masterId to RecipientRole.MASTER,
        )
        else -> emptyList()
    }

    /**
     * Stage 5 — delegates to the shared [DomainEventDispatchClassifier]
     * (single source of truth across all suppressible-path handlers).
     * Kept as an internal method so existing handler-test stays
     * grep-friendly; partition guarantees come from the classifier's
     * `else -> error(...)` arm + the handler test below.
     */
    internal fun classifyForDispatch(eventType: String): Triple<Boolean, Boolean, SuppressionCategory?> {
        val c = com.qleex.notifications.dispatch.DomainEventDispatchClassifier.classify(eventType)
        return Triple(c.isSuppressible, c.canSuppressByQuietHours, c.suppressionCategory)
    }

    companion object {
        /**
         * B8 / L1 — accept a [Clock] explicitly so callers can fix the wall-clock
         * in tests. Previously this used `Instant.now()` directly, making retry
         * backoff non-deterministic in unit tests. Two callers exist:
         *  - [BookingEmailSmsNotificationHandler] (instance scope, line 645) —
         *    passes its injected `clock`.
         *  - [com.qleex.notifications.delivery.NotificationDeliveryRetryProcessor]
         *    (independent scope) — passes its newly-injected `clock`.
         *
         * Exponential backoff: 30s × 2^attempts, capped at 3600s (1h).
         */
        fun calculateNextRetry(attempts: Int, clock: Clock): Instant {
            val delaySeconds = minOf(30L * (1L shl attempts), 3600L)
            return Instant.now(clock).plusSeconds(delaySeconds)
        }
    }
}
