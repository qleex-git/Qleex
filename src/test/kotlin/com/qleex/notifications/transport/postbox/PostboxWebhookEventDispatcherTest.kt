package com.qleex.notifications.transport.postbox

import com.qleex.notifications.EmailSuppressionService
import com.qleex.notifications.engagement.EmailEngagementService
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.unsubscribe.UnsubscribeService
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.testUser
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.UUID

/**
 * Unit-level coverage for [PostboxWebhookEventDispatcher] specifically against the
 * **Postbox** event-notification shape (top-level `eventId`, `mail.identityId`, no
 * SES-only fields like `feedbackId` / `sourceArn` / `tags`). Audit-2026-05-09 Phase 7
 * finding: the original `extractFailureReason` was tested only against SES Firehose-style
 * payloads, leaving room for silent failure if Postbox's actual shape diverged.
 */
@ExtendWith(MockitoExtension::class)
class PostboxWebhookEventDispatcherTest {

    private val deliveryRepository: NotificationDeliveryRepository = mock()
    private val dedupRepository: NotificationEmailWebhookDedupRepository = mock()
    private val engagementService: EmailEngagementService = mock()
    private val suppressionService: EmailSuppressionService = mock()
    private val unsubscribeService: UnsubscribeService = mock()
    private val meterRegistry = SimpleMeterRegistry()

    private lateinit var dispatcher: PostboxWebhookEventDispatcher

    @BeforeEach
    fun setUp() {
        dispatcher = PostboxWebhookEventDispatcher(
            deliveryRepository, dedupRepository, engagementService, suppressionService,
            unsubscribeService, meterRegistry,
        )
    }

    private fun delivery(
        messageId: String,
        eventType: String = "BOOKING_CREATED",
        userId: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001"),
    ): NotificationDelivery {
        val user = testUser(id = userId)
        return NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = user,
            channel = NotificationChannel.EMAIL,
            eventType = eventType,
            recipient = "user@example.com",
            id = UUID.randomUUID(),
        ).also { it.providerMessageId = messageId }
    }

    @Test
    fun `Bounce permanent on Postbox-shape payload sets PERMANENT and persists diagnosticCode`() {
        val messageId = "postbox-msg-001"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId)
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        val body = PostboxWebhookFixtures.bouncePermanent(providerMessageId = messageId)

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = body,
        )

        val saved = argumentCaptor<NotificationDelivery>()
        verify(deliveryRepository).save(saved.capture())
        assertEquals(DeliveryStatus.FAILED, saved.firstValue.status)
        assertEquals(FailureClass.PERMANENT, saved.firstValue.failureClass)
        assertNotNull(saved.firstValue.failedAt)
        // Postbox shape: bounce.bouncedRecipients[0].diagnosticCode (same path as SES).
        // Test pins the exact SMTP RFC 3463 status string from the fixture.
        assertTrue(
            saved.firstValue.errorMessage!!.startsWith("smtp; 550 5.1.1"),
            "expected diagnosticCode to be persisted as errorMessage, got: ${saved.firstValue.errorMessage}",
        )
    }

    @Test
    fun `Complaint on Postbox-shape payload sets PERMANENT and references complainedRecipients`() {
        val messageId = "postbox-msg-003"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId)
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        val body = PostboxWebhookFixtures.complaint(
            providerMessageId = messageId,
            recipientEmail = "spamflagger@example.com",
        )

        dispatcher.dispatch(
            eventKey = "$messageId:Complaint:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Complaint",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = body,
        )

        val saved = argumentCaptor<NotificationDelivery>()
        verify(deliveryRepository).save(saved.capture())
        assertEquals(DeliveryStatus.FAILED, saved.firstValue.status)
        assertEquals(FailureClass.PERMANENT, saved.firstValue.failureClass)
        // extractFailureReason path: complaint.complainedRecipients[0].emailAddress.
        // Audit-A1: the complainant address is now MASKED via PiiMasker before
        // being persisted (152-ФЗ minimisation). The error message preserves
        // debug value with `a***@example.com` shape.
        val errorMessage = saved.firstValue.errorMessage!!
        assertTrue(
            errorMessage.startsWith("complaint from ") && errorMessage.endsWith("@example.com"),
            "expected masked complainedRecipients email in errorMessage, got: $errorMessage",
        )
        // Raw local-part MUST NOT be present (PII discipline).
        assertTrue(
            !errorMessage.contains("spamflagger@example.com"),
            "errorMessage must NOT contain raw email; got: $errorMessage",
        )
    }

    @Test
    fun `Bounce with unknown providerMessageId is logged and ignored without crash`() {
        val messageId = "postbox-msg-unknown"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(null)

        val body = PostboxWebhookFixtures.bouncePermanent(providerMessageId = messageId)

        // Must not throw — row may have been retention-deleted; bridge keeps replaying for ≤7d.
        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = body,
        )

        verify(deliveryRepository, org.mockito.kotlin.never()).save(any())
    }

    @Test
    fun `Delivery on Postbox-shape payload refreshes sentAt for SENT row`() {
        // Per markDelivered: only stamps sentAt when row is currently SENT. The semantics
        // are "Postbox accepted" → "recipient MX accepted" — a richer timestamp on the same
        // SENT state. PENDING → DELIVERED would be weird (we never saw the original SENT)
        // and is intentionally a no-op (see "Delivery on PENDING row" below).
        val messageId = "postbox-msg-004"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId).also { it.status = DeliveryStatus.SENT }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        val saved = argumentCaptor<NotificationDelivery>()
        verify(deliveryRepository).save(saved.capture())
        assertEquals(DeliveryStatus.SENT, saved.firstValue.status)
        // sentAt updated to a recent instant (markDelivered uses Instant.now()).
        assertNotNull(saved.firstValue.sentAt)
    }

    @Test
    fun `Delivery for canary recipient — records email_canary_lag Timer + email_canary_delivered Counter`() {
        // PR-20 §10.6 — webhook-side canary signal closes the loop: send-side
        // counter (email.canary.send) catches Postbox-API failures; this catches
        // DKIM/DNS/recipient-MX failures end-to-end. Pin: a Delivery event
        // whose row.recipient matches the configured canary mailbox emits both
        // metrics so Loki / Grafana can alert on either "no send in 5 min"
        // OR "no delivery event in 5 min".
        val canaryRecipient = "canary@qleex.com"
        val canaryDispatcher = PostboxWebhookEventDispatcher(
            deliveryRepository, dedupRepository, engagementService, suppressionService,
            unsubscribeService, meterRegistry,
            canaryProperties = com.qleex.notifications.email.EmailCanaryProperties(
                enabled = true,
                recipient = canaryRecipient,
            ),
        )
        val messageId = "postbox-canary-001"
        val sendInstant = Instant.parse("2026-05-09T12:00:00Z")
        val occurredAt = Instant.parse("2026-05-09T12:00:08Z") // 8s lag
        val row = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099")),
            channel = NotificationChannel.EMAIL,
            eventType = "EMAIL_ADD_VERIFY",
            recipient = canaryRecipient,
            id = UUID.randomUUID(),
            createdAt = sendInstant,
        ).also {
            it.providerMessageId = messageId
            it.status = DeliveryStatus.SENT
        }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        canaryDispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        val timer = meterRegistry.find("email.canary.lag").timer()
        assertNotNull(timer, "Expected email.canary.lag Timer to be registered after canary Delivery")
        assertEquals(1L, timer!!.count(), "Expected exactly one canary lag sample")
        // 8s = 8000 ms. Allow ±100ms slack against Timer's internal precision.
        val recordedMs = timer.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(
            recordedMs in 7900.0..8100.0,
            "Expected ~8000ms lag, got $recordedMs",
        )
        assertEquals(
            1.0,
            meterRegistry.counter("email.canary.delivered").count(),
            "Expected email.canary.delivered counter incremented once",
        )
    }

    @Test
    fun `Delivery for non-canary recipient — does NOT record email_canary_lag`() {
        // Defence: the canary lag signal is for the ONE configured mailbox.
        // Production user emails should never inflate the canary distribution.
        val canaryDispatcher = PostboxWebhookEventDispatcher(
            deliveryRepository, dedupRepository, engagementService, suppressionService,
            unsubscribeService, meterRegistry,
            canaryProperties = com.qleex.notifications.email.EmailCanaryProperties(
                enabled = true,
                recipient = "canary@qleex.com",
            ),
        )
        val messageId = "postbox-real-001"
        val occurredAt = Instant.parse("2026-05-09T12:00:08Z")
        val row = delivery(messageId).also { it.status = DeliveryStatus.SENT } // recipient = "user@example.com"
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        canaryDispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        assertEquals(
            null,
            meterRegistry.find("email.canary.lag").timer(),
            "email.canary.lag Timer must not be registered for non-canary recipients",
        )
        assertEquals(
            0.0,
            meterRegistry.counter("email.canary.delivered").count(),
            "email.canary.delivered must stay zero for non-canary recipients",
        )
    }

    @Test
    fun `Delivery without canary configured — no canary metrics emitted (canaryProperties null)`() {
        // Production-equivalent path: in environments where the canary is
        // OFF (default), the EmailCanaryScheduler bean isn't even created
        // (@ConditionalOnProperty), and the dispatcher receives null. Pin
        // that the null path is a clean no-op — no NPE, no spurious
        // metrics from any Delivery event.
        val messageId = "postbox-msg-no-canary"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId, eventType = "BOOKING_CONFIRMED").also { it.status = DeliveryStatus.SENT }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        // Use the default `dispatcher` from setUp — it has no canaryProperties.
        dispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        // No canary-named metric should appear.
        assertEquals(null, meterRegistry.find("email.canary.lag").timer())
        assertEquals(0.0, meterRegistry.counter("email.canary.delivered").count())
    }

    @Test
    fun `Delivery for canary recipient on FAILED row — no canary metrics (PR-20 review-fix MED-2)`() {
        // PR-20 review-fix MED-2: a late Delivery event for a canary row
        // already in FAILED / PENDING state must NOT inflate the canary
        // lag distribution. Canary lag semantics = "time from send to
        // confirmed SENT→DELIVERED transition", not "any Delivery event
        // regardless of row state". Pin: status=FAILED row → no metric.
        val canaryRecipient = "canary@qleex.com"
        val canaryDispatcher = PostboxWebhookEventDispatcher(
            deliveryRepository, dedupRepository, engagementService, suppressionService,
            unsubscribeService, meterRegistry,
            canaryProperties = com.qleex.notifications.email.EmailCanaryProperties(
                enabled = true,
                recipient = canaryRecipient,
            ),
        )
        val messageId = "postbox-canary-failed"
        val occurredAt = Instant.parse("2026-05-09T12:00:08Z")
        val row = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099")),
            channel = NotificationChannel.EMAIL,
            eventType = "EMAIL_ADD_VERIFY",
            recipient = canaryRecipient,
            id = UUID.randomUUID(),
        ).also {
            it.providerMessageId = messageId
            it.status = DeliveryStatus.FAILED // <-- non-SENT terminal state
        }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        canaryDispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        // No canary-named metric should appear — the row was in FAILED
        // state, so the surrounding markDelivered if-block doesn't fire,
        // and the gated recordCanaryLagIfApplicable doesn't run.
        assertEquals(
            null,
            meterRegistry.find("email.canary.lag").timer(),
            "Canary lag must NOT be recorded when row is not in SENT state",
        )
        assertEquals(
            0.0,
            meterRegistry.counter("email.canary.delivered").count(),
            "Canary delivered counter must NOT increment for non-SENT rows",
        )
    }

    @Test
    fun `Delivery for canary with negative duration (clock skew) — clamps to zero`() {
        // Defence: row.createdAt > occurredAt by 1-2s is plausible from API
        // server vs Postbox event-source clock drift. Don't pollute the
        // distribution with negative values that would skew p95.
        val canaryRecipient = "canary@qleex.com"
        val canaryDispatcher = PostboxWebhookEventDispatcher(
            deliveryRepository, dedupRepository, engagementService, suppressionService,
            unsubscribeService, meterRegistry,
            canaryProperties = com.qleex.notifications.email.EmailCanaryProperties(
                enabled = true,
                recipient = canaryRecipient,
            ),
        )
        val messageId = "postbox-canary-skew"
        val sendInstant = Instant.parse("2026-05-09T12:00:10Z")
        val occurredAt = Instant.parse("2026-05-09T12:00:08Z") // 2s BEFORE send (skew)
        val row = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099")),
            channel = NotificationChannel.EMAIL,
            eventType = "EMAIL_ADD_VERIFY",
            recipient = canaryRecipient,
            id = UUID.randomUUID(),
            createdAt = sendInstant,
        ).also {
            it.providerMessageId = messageId
            it.status = DeliveryStatus.SENT
        }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        canaryDispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        val timer = meterRegistry.find("email.canary.lag").timer()
        assertNotNull(timer)
        // Should clamp to 0 ms, not record -2000 ms.
        assertEquals(0.0, timer!!.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS))
    }

    @Test
    fun `Delivery on PENDING row is a no-op (no save)`() {
        // Late Delivery on a row that didn't reach SENT means we never saw the original
        // SES SendEmail success — refusing to flip avoids overwriting failed/retry state.
        val messageId = "postbox-msg-004"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId).also { it.status = DeliveryStatus.PENDING }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        verify(deliveryRepository, org.mockito.kotlin.never()).save(any())
    }

    @Test
    fun `Bounce Permanent records hard-bounce suppression for every bouncedRecipient`() {
        val messageId = "postbox-msg-001"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(delivery(messageId))

        val body = PostboxWebhookFixtures.bouncePermanent(
            providerMessageId = messageId,
            recipientEmail = "user@example.com",
        )

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = body,
        )

        // Per Postbox-shape: bounce.bouncedRecipients[].emailAddress + bounce.bounceSubType.
        verify(suppressionService).recordHardBounce(
            email = eq("user@example.com"),
            bounceSubtype = eq("Undetermined"),
            sourceMessageId = eq(messageId),
        )
    }

    @Test
    fun `Bounce Transient does NOT record suppression (mailbox full resolves itself)`() {
        val messageId = "postbox-msg-002"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(delivery(messageId))

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.bounceTransient(providerMessageId = messageId),
        )

        verify(suppressionService, org.mockito.kotlin.never()).recordHardBounce(any(), any(), any())
    }

    @Test
    fun `Complaint records complaint suppression for every complainedRecipient`() {
        val messageId = "postbox-msg-003"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(delivery(messageId))

        dispatcher.dispatch(
            eventKey = "$messageId:Complaint:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Complaint",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.complaint(
                providerMessageId = messageId,
                recipientEmail = "spamflagger@example.com",
            ),
        )

        verify(suppressionService).recordComplaint(
            email = eq("spamflagger@example.com"),
            sourceMessageId = eq(messageId),
        )
    }

    @Test
    fun `Bounce Permanent on unknown messageId still records suppression (delivery row optional)`() {
        // Suppression must happen even if we lost the delivery row (retention deletion / out-of-
        // band send). The address is bad regardless of our DB state — refusing future sends is
        // the whole point of the table.
        val messageId = "postbox-msg-orphan"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(null)

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.bouncePermanent(
                providerMessageId = messageId,
                recipientEmail = "orphan@example.com",
            ),
        )

        verify(deliveryRepository, org.mockito.kotlin.never()).save(any())
        verify(suppressionService).recordHardBounce(eq("orphan@example.com"), any(), eq(messageId))
    }

    // ── Unsubscribe / DeliveryDelay / Send — added 2026-05-13 after Yandex Postbox API audit.
    //
    // Yandex docs (yandex.cloud/en/docs/postbox/concepts/notification) confirm Postbox emits
    // these eventTypes. Prior code stubbed `subscription`/`subscriptionchange` (which are NOT
    // real Yandex eventTypes) and ignored the real `unsubscribe` event.

    @Test
    fun `Unsubscribe on marketing-stream delivery row applies opt-out`() {
        val messageId = "postbox-msg-005"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val userId = UUID.fromString("00000000-0000-0000-0000-000000000099")
        val row = delivery(messageId, eventType = "REBOOK_REMINDER", userId = userId)
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)
        whenever(unsubscribeService.applyOptOut(eq(userId), eq(SuppressionCategory.REBOOK_REMINDERS), eq("postbox-webhook"))).thenReturn(true)

        dispatcher.dispatch(
            eventKey = "$messageId:Unsubscribe:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Unsubscribe",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.unsubscribe(providerMessageId = messageId, contactList = "rebook-reminders"),
        )

        verify(unsubscribeService).applyOptOut(
            userId = eq(userId),
            category = eq(SuppressionCategory.REBOOK_REMINDERS),
            source = eq("postbox-webhook"),
        )
        assertEquals(
            1.0,
            meterRegistry.counter(
                "notification.email.webhook.unsubscribe",
                "outcome", "applied",
                "category", "REBOOK_REMINDERS",
            ).count(),
        )
    }

    @Test
    fun `Unsubscribe on transactional delivery row does NOT apply opt-out`() {
        // Postbox can emit Unsubscribe for transactional emails (every email carries
        // List-Unsubscribe header per RFC 8058). For transactional eventTypes there is no
        // matching SuppressionCategory — opt-out is a no-op (matches product design that
        // booking confirmations always deliver).
        val messageId = "postbox-msg-005t"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId, eventType = "BOOKING_CONFIRMED")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Unsubscribe:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Unsubscribe",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.unsubscribe(providerMessageId = messageId),
        )

        verify(unsubscribeService, never()).applyOptOut(any(), any(), any())
        assertEquals(
            1.0,
            meterRegistry.counter(
                "notification.email.webhook.unsubscribe",
                "outcome", "unmapped_category",
                "eventType", "BOOKING_CONFIRMED",
            ).count(),
        )
    }

    @Test
    fun `Unsubscribe with no delivery row records no_delivery_row metric and skips`() {
        val messageId = "postbox-msg-005orphan"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(null)

        dispatcher.dispatch(
            eventKey = "$messageId:Unsubscribe:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Unsubscribe",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.unsubscribe(providerMessageId = messageId),
        )

        verify(unsubscribeService, never()).applyOptOut(any(), any(), any())
        assertEquals(
            1.0,
            meterRegistry.counter(
                "notification.email.webhook.unsubscribe",
                "outcome", "no_delivery_row",
            ).count(),
        )
    }

    @Test
    fun `DeliveryDelay increments delay metric and does NOT mutate delivery row`() {
        val messageId = "postbox-msg-006"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        // Stub to ensure even if dispatcher tried to look up the row, no mutation happens.
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId))
            .thenReturn(delivery(messageId).also { it.status = DeliveryStatus.SENT })

        dispatcher.dispatch(
            eventKey = "$messageId:DeliveryDelay:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "DeliveryDelay",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.deliveryDelay(providerMessageId = messageId, delayType = "GeneralFailure"),
        )

        verify(deliveryRepository, never()).save(any())
        assertEquals(
            1.0,
            meterRegistry.counter("notification.email.webhook.delivery_delay", "delayType", "GeneralFailure").count(),
        )
    }

    @Test
    fun `Send is a silent skip with no row mutation and no unknown-event metric`() {
        // Postbox emits Send when it has queued the message; we already track this from the
        // SDK call's return value. Webhook is redundant. The branch exists to avoid logging
        // it as an unknown eventType.
        val messageId = "postbox-msg-007"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")

        dispatcher.dispatch(
            eventKey = "$messageId:Send:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Send",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.send(providerMessageId = messageId),
        )

        verify(deliveryRepository, never()).save(any())
        verify(unsubscribeService, never()).applyOptOut(any(), any(), any())
        // Must NOT count as unknown — Send is an expected event we deliberately ignore.
        assertEquals(
            0.0,
            meterRegistry.counter("notification.email.webhook.unknown_event", "eventType", "send").count(),
        )
    }

    @Test
    fun `truly unknown event type increments unknown_event counter`() {
        val messageId = "postbox-msg-???"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")

        dispatcher.dispatch(
            eventKey = "$messageId:NewFutureType:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "NewFutureType",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.send(providerMessageId = messageId), // payload shape doesn't matter
        )

        assertEquals(
            1.0,
            meterRegistry.counter("notification.email.webhook.unknown_event", "eventType", "newfuturetype").count(),
        )
    }

    @Test
    fun `dedup row inserted before any state mutation`() {
        val messageId = "postbox-msg-001"
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val row = delivery(messageId)
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.bouncePermanent(providerMessageId = messageId),
        )

        // Order matters: dedup save first (PK violation aborts the whole tx), state mutation second.
        val inOrder = org.mockito.Mockito.inOrder(dedupRepository, deliveryRepository)
        inOrder.verify(dedupRepository).save(any())
        inOrder.verify(deliveryRepository).save(any())
    }

    // ============================================================
    // ADR 0012 §Phase 6.3 — synthetic-template monitor bucketing
    // ============================================================
    // The synthetic monitor sends every active email template to a single
    // engineering-controlled mailbox once daily. The webhook dispatcher
    // must (a) bucket Bounce/Complaint/Delivery events for that recipient
    // to per-template `email.synthetic.*` counters, and (b) SKIP the
    // suppression-list registration that would otherwise permanently
    // silence the monitor after one bounce. Tests below pin both branches.

    private fun syntheticDispatcher(syntheticRecipient: String = "synthetic@qleex.com"):
        PostboxWebhookEventDispatcher = PostboxWebhookEventDispatcher(
        deliveryRepository, dedupRepository, engagementService, suppressionService,
        unsubscribeService, meterRegistry,
        canaryProperties = com.qleex.notifications.email.EmailCanaryProperties(
            enabled = true,
            recipient = "canary@qleex.com",
        ),
        campaignAutoPauseService = null,
        syntheticProperties = com.qleex.notifications.synthetic.EmailSyntheticProperties(
            enabled = true,
            recipient = syntheticRecipient,
        ),
    )

    @Test
    fun `Delivery for synthetic recipient — buckets to email_synthetic_delivered with template tag`() {
        val syntheticRecipient = "synthetic@qleex.com"
        val dispatcher = syntheticDispatcher(syntheticRecipient)
        val messageId = "postbox-synthetic-delivered-001"
        val occurredAt = Instant.parse("2026-05-18T04:30:00Z")
        val row = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = testUser(),
            channel = NotificationChannel.EMAIL,
            eventType = "SYNTHETIC_PROBE_BOOKING_CONFIRMED",
            recipient = syntheticRecipient,
            id = UUID.randomUUID(),
            createdAt = occurredAt.minusSeconds(60),
        ).also {
            it.providerMessageId = messageId
            it.status = DeliveryStatus.SENT
        }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Delivery:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Delivery",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.delivery(providerMessageId = messageId),
        )

        // Template label is the inverse-transform of the SYNTHETIC_PROBE_ prefix
        // convention (SYNTHETIC_PROBE_BOOKING_CONFIRMED → booking-confirmed).
        assertEquals(
            1.0,
            meterRegistry.counter("email.synthetic.delivered", "template", "booking-confirmed").count(),
            "Expected email.synthetic.delivered{template=booking-confirmed} incremented once",
        )
    }

    @Test
    fun `Bounce for synthetic recipient — buckets to synthetic counter AND SKIPS suppression`() {
        val syntheticRecipient = "synthetic@qleex.com"
        val dispatcher = syntheticDispatcher(syntheticRecipient)
        val messageId = "postbox-synthetic-bounce-001"
        val occurredAt = Instant.parse("2026-05-18T04:30:00Z")
        val row = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = testUser(),
            channel = NotificationChannel.EMAIL,
            eventType = "SYNTHETIC_PROBE_OTP_LOGIN",
            recipient = syntheticRecipient,
            id = UUID.randomUUID(),
        ).also { it.providerMessageId = messageId }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.bouncePermanent(
                providerMessageId = messageId,
                recipientEmail = syntheticRecipient,
            ),
        )

        assertEquals(
            1.0,
            meterRegistry.counter("email.synthetic.bounce", "template", "otp-login").count(),
            "Expected email.synthetic.bounce{template=otp-login} incremented once",
        )

        // CRITICAL — review-fix C1: the synthetic recipient must NEVER be
        // registered in the suppression list. Without this guard a single
        // bounce of synthetic@qleex.com permanently silences the monitor
        // via EmailDeliveryService's pre-send suppression check.
        verify(suppressionService, never()).recordHardBounce(eq(syntheticRecipient), any(), any())
    }

    @Test
    fun `Complaint for synthetic recipient — buckets to synthetic counter AND SKIPS suppression`() {
        val syntheticRecipient = "synthetic@qleex.com"
        val dispatcher = syntheticDispatcher(syntheticRecipient)
        val messageId = "postbox-synthetic-complaint-001"
        val occurredAt = Instant.parse("2026-05-18T04:30:00Z")
        val row = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = testUser(),
            channel = NotificationChannel.EMAIL,
            eventType = "SYNTHETIC_PROBE_BOOKING_CANCELLED",
            recipient = syntheticRecipient,
            id = UUID.randomUUID(),
        ).also { it.providerMessageId = messageId }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Complaint:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Complaint",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.complaint(
                providerMessageId = messageId,
                recipientEmail = syntheticRecipient,
            ),
        )

        assertEquals(
            1.0,
            meterRegistry.counter("email.synthetic.complaint", "template", "booking-cancelled").count(),
        )
        verify(suppressionService, never()).recordComplaint(eq(syntheticRecipient), any())
    }

    @Test
    fun `Bounce for NON-synthetic recipient — does NOT touch synthetic counters AND DOES register suppression`() {
        val dispatcher = syntheticDispatcher()
        val messageId = "postbox-real-bounce-001"
        val occurredAt = Instant.parse("2026-05-18T04:30:00Z")
        val realUserEmail = "user@example.com"
        val row = delivery(messageId).also { it.providerMessageId = messageId }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Bounce:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Bounce",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.bouncePermanent(
                providerMessageId = messageId,
                recipientEmail = realUserEmail,
            ),
        )

        // Synthetic counters untouched — the recipient-match guard works correctly.
        assertEquals(0, meterRegistry.find("email.synthetic.bounce").counters().size)
        // Real-user suppression DID happen (regression guard: the C1 fix must
        // ONLY skip the synthetic recipient, not all bounces).
        verify(suppressionService).recordHardBounce(eq(realUserEmail), any(), eq(messageId))
    }

    @Test
    fun `unknown event kind on synthetic recipient — no counter side-effect`() {
        // Defence: recordSyntheticIfApplicable is called from applyBounceLike
        // (Bounce, Complaint) and markDelivered (Delivery). If a future
        // webhook handler adds another event type and calls
        // recordSyntheticIfApplicable with an unknown `kind`, the method
        // logs a warning and skips. This pins that no metric gets
        // fabricated for an unknown bucket.
        val syntheticRecipient = "synthetic@qleex.com"
        val dispatcher = syntheticDispatcher(syntheticRecipient)
        val messageId = "postbox-synthetic-send-001"
        val occurredAt = Instant.parse("2026-05-18T04:30:00Z")
        // Send events don't trigger recordSyntheticIfApplicable at all today,
        // so we use that as the no-side-effect baseline.
        val row = NotificationDelivery(
            outboxEventId = UUID.randomUUID(),
            user = testUser(),
            channel = NotificationChannel.EMAIL,
            eventType = "SYNTHETIC_PROBE_OTP_LOGIN",
            recipient = syntheticRecipient,
            id = UUID.randomUUID(),
        ).also { it.providerMessageId = messageId }
        whenever(deliveryRepository.findFirstByProviderMessageId(messageId)).thenReturn(row)

        dispatcher.dispatch(
            eventKey = "$messageId:Send:${occurredAt.toEpochMilli()}",
            providerMessageId = messageId,
            eventType = "Send",
            occurredAt = occurredAt,
            cleanupAfter = occurredAt.plusSeconds(7 * 24 * 3600),
            body = PostboxWebhookFixtures.send(providerMessageId = messageId),
        )

        assertEquals(0, meterRegistry.find("email.synthetic.bounce").counters().size)
        assertEquals(0, meterRegistry.find("email.synthetic.complaint").counters().size)
        assertEquals(0, meterRegistry.find("email.synthetic.delivered").counters().size)
    }
}
