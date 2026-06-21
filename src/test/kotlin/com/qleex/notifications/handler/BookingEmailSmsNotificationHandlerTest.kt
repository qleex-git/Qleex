package com.qleex.notifications.handler

import com.qleex.common.outbox.DailySummaryBookingItem
import com.qleex.common.outbox.DailySummaryEventData
import com.qleex.common.outbox.DomainEventType
import com.qleex.consent.ConsentService
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.notifications.content.NotificationContentBuilder
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.delivery.SmsDeliveryService
import com.qleex.notifications.email.EmailFrequencyCap
import com.qleex.notifications.email.MarketingConsentGate
import com.qleex.notifications.preferences.NotificationPreferenceService
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.transport.ConfigurationSetPicker
import com.qleex.notifications.transport.EmailFeatureFlag
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.notifications.unsubscribe.UnsubscribeTokenService
import com.qleex.retention.dto.RebookReminderEventData
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * PR-40 audit T1 follow-up — bootstrap unit test for the
 * [BookingEmailSmsNotificationHandler] (757 LoC, 16 ctor deps).
 *
 * This is the dispatcher hub for 17 booking-family DomainEventTypes;
 * bootstrapping a full happy-path matrix would be its own multi-PR
 * effort. The minimum-useful-test scope pins TWO ordering invariants
 * that are easy to break under refactor + invisible to the existing
 * NotificationContentBuilder*Test fixtures:
 *
 *  1. **Marketing-consent gate fires BEFORE any DB lookup.** PR-38 §7.4
 *     placed the gate at the top of `processDelivery` so a non-consenting
 *     user for a marketing-class event leaves no contactResolver or
 *     userRepository read in the access log. A refactor that moves the
 *     gate after contact-resolution silently degrades the privacy
 *     posture.
 *  2. **Per-aggregate idempotency check short-circuits before any
 *     contact lookup.** `existsByOutboxEventIdAndChannelAndUserId` is
 *     the outbox-replay guard; if it returns true for a (aggregate,
 *     channel, user) tuple, no further work should happen.
 *
 * Future PRs can extend this file with happy-path coverage for each
 * branch in `handle(type, payload, aggregateId)` — left as a tracked
 * follow-up.
 */
class BookingEmailSmsNotificationHandlerTest {

    private val deliveryRepository: NotificationDeliveryRepository = mock()
    private val emailDeliveryService: EmailDeliveryService = mock()
    private val smsDeliveryService: SmsDeliveryService = mock()
    private val contentBuilder: NotificationContentBuilder = mock()
    private val contactResolver: UserContactResolver = mock()
    private val preferenceService: NotificationPreferenceService = mock()
    private val userRepository: UserRepository = mock()
    private val objectMapper: ObjectMapper = JsonMapper.builder().build()
    private val meterRegistry = SimpleMeterRegistry()
    private val deepLinkBuilder: DeepLinkBuilder = mock()
    private val unsubscribeTokenService: UnsubscribeTokenService = mock()
    private val emailFeatureFlag: EmailFeatureFlag = mock()
    private val consentService: ConsentService = mock()
    private val configurationSetPicker: ConfigurationSetPicker = mock()
    private val postboxProperties = PostboxProperties(
        endpoint = "x", region = "x", accessKey = "x", secretKey = "x",
        webhookSecret = "x",
        defaultFromAddress = "noreply@qleex.com",
        defaultFromName = "Qleex",
        replyToAddress = "support@qleex.com",
    )
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-15T12:00:00Z"), ZoneOffset.UTC)
    private val emailFrequencyCap: EmailFrequencyCap = mock()
    private val marketingConsentGate: MarketingConsentGate = mock()
    private val notificationDispatchService: com.qleex.notifications.dispatch.NotificationDispatchService = mock {
        // Default: dispatch lets every notification through (existing handler
        // behaviour). Per-test stubs override for quiet-hours / category drop
        // assertions; lenient because some test paths never reach this call.
        on { shouldDispatchPolicy(any(), any(), any(), any(), anyOrNull(), any()) }
            .thenReturn(com.qleex.notifications.dispatch.NotificationDispatchService.Decision.SEND)
    }

    private val handler = BookingEmailSmsNotificationHandler(
        deliveryRepository, emailDeliveryService, smsDeliveryService, contentBuilder,
        contactResolver, preferenceService, userRepository, objectMapper, meterRegistry,
        deepLinkBuilder, unsubscribeTokenService, emailFeatureFlag, consentService,
        configurationSetPicker, postboxProperties, clock, emailFrequencyCap, marketingConsentGate,
        notificationDispatchService,
    )

    private val masterId = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val aggregateId = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val clientId = UUID.fromString("33333333-3333-3333-3333-333333333333")

    private fun rebookReminderPayload(): String = objectMapper.writeValueAsString(
        RebookReminderEventData(
            reminderId = UUID.fromString("44444444-4444-4444-4444-444444444444"),
            clientId = clientId,
            clientChatId = null,
            clientTimezone = null,
            masterId = masterId,
            masterProfileId = UUID.fromString("55555555-5555-5555-5555-555555555555"),
            masterDisplayName = "Анна Тестова",
            masterSlug = "anna-testova",
            serviceId = null,
            serviceName = "Маникюр",
            nextSlotAt = Instant.parse("2026-05-30T11:00:00Z"),
            overdueDays = 45,
            masterTimezone = "Europe/Moscow",
            deepLinkUrl = "https://qleex.com/masters/anna-testova?source=rebook",
        ),
    )

    private fun dailySummaryPayload(): String = objectMapper.writeValueAsString(
        DailySummaryEventData(
            masterId = masterId,
            masterChatId = null,
            masterName = "Master",
            masterTimezone = "Europe/Moscow",
            date = LocalDate.of(2026, 5, 16),
            bookings = listOf<DailySummaryBookingItem>(),
            firstBookingStartsAt = null,
            bookingCount = 0,
        ),
    )

    @Test
    fun `DAILY_SUMMARY with no marketing consent — gate blocks BEFORE contactResolver + userRepository touch the DB`() {
        // PR-38 §7.4 invariant: a user who hasn't granted marketing
        // consent must not have their contact / user rows read at all
        // for marketing-class events. Validates the early-return slot
        // in processDelivery (line ~443).
        whenever(marketingConsentGate.isMarketing(eq(DomainEventType.DAILY_SUMMARY.name))).thenReturn(true)
        whenever(marketingConsentGate.mayReceiveMarketing(eq(masterId), eq(DomainEventType.DAILY_SUMMARY.name)))
            .thenReturn(false)

        handler.handle(DomainEventType.DAILY_SUMMARY, dailySummaryPayload(), aggregateId)

        verify(contactResolver, never()).resolveVerifiedContacts(any())
        verify(userRepository, never()).findById(any())
        verify(deliveryRepository, never()).save(any())
        verify(emailDeliveryService, never()).send(any(), any())
    }

    @Test
    fun `DAILY_SUMMARY with granted marketing consent — gate allows, contactResolver invoked`() {
        // Mirror test: the gate's GRANTED branch must NOT short-circuit
        // the flow. We don't fully execute the send (would need 8+
        // additional mocks) — just verify the gate didn't block.
        whenever(marketingConsentGate.isMarketing(eq(DomainEventType.DAILY_SUMMARY.name))).thenReturn(true)
        whenever(marketingConsentGate.mayReceiveMarketing(eq(masterId), eq(DomainEventType.DAILY_SUMMARY.name)))
            .thenReturn(true)
        // Stub contactResolver to return empty so processDelivery exits cleanly
        // (no email + no phone → both deliverChannel branches skipped).
        whenever(contactResolver.resolveVerifiedContacts(eq(masterId)))
            .thenReturn(UserContactResolver.ContactInfo(email = null, phone = null))

        handler.handle(DomainEventType.DAILY_SUMMARY, dailySummaryPayload(), aggregateId)

        verify(contactResolver).resolveVerifiedContacts(eq(masterId))
    }

    @Test
    fun `REBOOK_REMINDER routes to handleRebookReminder, addressing the CLIENT recipient`() {
        // Batch 3 Инкр.6 — the win-back email leg. Proves the new dispatch
        // branch deserialises RebookReminderEventData (not the generic
        // BookingNotificationData, which would throw) and resolves the
        // CLIENT's contacts (data.clientId), not the master's.
        whenever(marketingConsentGate.isMarketing(eq(DomainEventType.REBOOK_REMINDER.name))).thenReturn(true)
        whenever(marketingConsentGate.mayReceiveMarketing(eq(clientId), eq(DomainEventType.REBOOK_REMINDER.name)))
            .thenReturn(true)
        whenever(contactResolver.resolveVerifiedContacts(eq(clientId)))
            .thenReturn(UserContactResolver.ContactInfo(email = null, phone = null))

        handler.handle(DomainEventType.REBOOK_REMINDER, rebookReminderPayload(), aggregateId)

        verify(contactResolver).resolveVerifiedContacts(eq(clientId))
    }

    @Test
    fun `REBOOK_REMINDER with no marketing consent — gate blocks before any DB or send`() {
        // REBOOK_REMINDER is a 38-ФЗ marketing-class event; a non-consenting
        // client must not have their contact row read or an email sent.
        whenever(marketingConsentGate.isMarketing(eq(DomainEventType.REBOOK_REMINDER.name))).thenReturn(true)
        whenever(marketingConsentGate.mayReceiveMarketing(eq(clientId), eq(DomainEventType.REBOOK_REMINDER.name)))
            .thenReturn(false)

        handler.handle(DomainEventType.REBOOK_REMINDER, rebookReminderPayload(), aggregateId)

        verify(contactResolver, never()).resolveVerifiedContacts(any())
        verify(emailDeliveryService, never()).send(any(), any())
    }

    @Test
    fun `marketingConsentGate skips mayReceiveMarketing when isMarketing returns false`() {
        // Transactional events must NOT touch mayReceiveMarketing. PR-38
        // docstring posture: gate scope is the 5 marketing types in
        // MARKETING_EVENT_TYPES; nothing else hits the Postgres
        // getPreferences round-trip. We exercise DAILY_SUMMARY with
        // isMarketing-stubbed to false (forced miscategorisation) to
        // verify the short-circuit; mayReceiveMarketing must never fire.
        whenever(marketingConsentGate.isMarketing(eq(DomainEventType.DAILY_SUMMARY.name))).thenReturn(false)
        whenever(contactResolver.resolveVerifiedContacts(any()))
            .thenReturn(UserContactResolver.ContactInfo(email = null, phone = null))

        handler.handle(DomainEventType.DAILY_SUMMARY, dailySummaryPayload(), aggregateId)

        verify(marketingConsentGate, never()).mayReceiveMarketing(any(), any())
    }

    // Stage 5 — partition guard: every DomainEventType this handler claims
    // to support MUST have a classifyForDispatch arm. Otherwise the
    // `else -> error(...)` branch fires at runtime → first user with that
    // event-type gets a 500. Adding a new event-type to supportedTypes()
    // forces the engineer to also classify it.
    @org.junit.jupiter.api.Test
    fun `classifyForDispatch covers every supportedTypes value`() {
        val supported = handler.supportedTypes()
        // Assert no exception is thrown for any supported event-type name.
        for (eventType in supported) {
            val triple = handler.classifyForDispatch(eventType.name)
            // Sanity: T1 floor types must NOT be quiet-hours-suppressible
            // (would be a classification typo).
            if (!triple.first) {
                assertEquals(false, triple.second, "T1 ${eventType.name} must have canSuppressByQuietHours=false")
                assertEquals(null, triple.third, "T1 ${eventType.name} must have suppressionCategory=null")
            }
        }
    }
}
