package com.qleex.notifications.push

import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.push.entity.PushDeliveryAttempt
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.notifications.push.payload.*
import com.qleex.notifications.push.repository.PushDeliveryAttemptRepository
import com.qleex.notifications.push.transport.PushTransport
import com.qleex.notifications.push.transport.PushTransportResult
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class PushDeliveryOrchestratorTest {

    @Mock lateinit var endpointService: PushEndpointService

    @Mock lateinit var transport: PushTransport

    @Mock lateinit var attemptRepository: PushDeliveryAttemptRepository

    @Mock lateinit var appBadgeCountService: AppBadgeCountService

    private lateinit var orchestrator: PushDeliveryOrchestrator
    private val meterRegistry = SimpleMeterRegistry()

    private val userId = UUID.randomUUID()
    private val user = User(role = Role.CLIENT).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, userId)
    }

    private val testPayload = PushPayload(
        title = "Test",
        body = "Test body",
        collapseKey = "booking-123",
        navigation = PushNavigation(entityType = "BOOKING", entityId = "123", webUrl = "/bookings?open=123"),
    )

    @BeforeEach
    fun setUp() {
        orchestrator = PushDeliveryOrchestrator(
            endpointService = endpointService,
            transports = listOf(transport),
            attemptRepository = attemptRepository,
            meterRegistry = meterRegistry,
            appBadgeCountService = appBadgeCountService,
        )
        // Enrichment runs for every delivery that has ≥1 endpoint; lenient so the
        // no-endpoints test (which returns before enrichment) doesn't trip strict stubbing.
        Mockito.lenient().`when`(appBadgeCountService.countFor(any())).thenReturn(0)
    }

    private fun setupTransportStubs() {
        whenever(transport.supports(PushPlatform.WEB, PushProvider.WEB_PUSH)).thenReturn(true)
        whenever(attemptRepository.save(any<PushDeliveryAttempt>())).thenAnswer { it.arguments[0] }
    }

    private fun makeEndpoint(
        id: UUID = UUID.randomUUID(),
        platform: PushPlatform = PushPlatform.WEB,
        provider: PushProvider = PushProvider.WEB_PUSH,
    ) = PushEndpoint(
        user = user,
        platform = platform,
        provider = provider,
        endpoint = "https://push.example.com/$id",
        p256dh = "key",
        authSecret = "auth",
    ).apply {
        val f = PushEndpoint::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, id)
    }

    private fun makeDelivery() = NotificationDelivery(
        outboxEventId = UUID.randomUUID(),
        user = user,
        channel = NotificationChannel.PUSH,
        eventType = "BOOKING_CREATED",
        recipient = "push:$userId",
    )

    @Test
    fun `fan-out to 3 endpoints, 2 success results in Sent`() {
        setupTransportStubs()
        val ep1 = makeEndpoint()
        val ep2 = makeEndpoint()
        val ep3 = makeEndpoint()
        whenever(endpointService.getActiveEndpoints(userId)).thenReturn(listOf(ep1, ep2, ep3))

        whenever(transport.send(eq(ep1), any(), any())).thenReturn(PushTransportResult.Success())
        whenever(transport.send(eq(ep2), any(), any())).thenReturn(PushTransportResult.Failed(500, FailureClass.TRANSIENT, "server error"))
        whenever(transport.send(eq(ep3), any(), any())).thenReturn(PushTransportResult.Success())

        val result = orchestrator.deliver(makeDelivery(), testPayload)

        assertTrue(result is DeliveryResult.Sent)
        verify(endpointService).markSuccess(ep1.id!!)
        verify(endpointService).markSuccess(ep3.id!!)
        // A 5xx TRANSIENT failure must not count toward the endpoint's prune threshold.
        verify(endpointService).markTransientFailure(ep2.id!!)
        verify(endpointService, never()).markFailure(eq(ep2.id!!), any())
    }

    @Test
    fun `endpoint with no matching transport is skipped, not marked failed, and reported TRANSIENT`() {
        val ep1 = makeEndpoint()
        whenever(endpointService.getActiveEndpoints(userId)).thenReturn(listOf(ep1))
        // transport.supports(...) returns false for WEB_PUSH here (no stub → default false).

        val result = orchestrator.deliver(makeDelivery(), testPayload)

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.TRANSIENT, (result as DeliveryResult.Failed).failureClass)
        verify(transport, never()).send(any(), any(), any())
        verify(endpointService, never()).markFailure(any(), any())
        verify(endpointService, never()).markTransientFailure(any())
        verify(attemptRepository, never()).save(any<PushDeliveryAttempt>())
    }

    @Test
    fun `all permanent failures results in Failed PERMANENT`() {
        setupTransportStubs()
        val ep1 = makeEndpoint()
        val ep2 = makeEndpoint()
        whenever(endpointService.getActiveEndpoints(userId)).thenReturn(listOf(ep1, ep2))

        whenever(transport.send(eq(ep1), any(), any())).thenReturn(PushTransportResult.Failed(410, FailureClass.INVALID_RECIPIENT, "gone"))
        whenever(transport.send(eq(ep2), any(), any())).thenReturn(PushTransportResult.Failed(403, FailureClass.PERMANENT, "forbidden"))

        val result = orchestrator.deliver(makeDelivery(), testPayload)

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.PERMANENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `no active endpoints results in Failed INVALID_RECIPIENT`() {
        whenever(endpointService.getActiveEndpoints(userId)).thenReturn(emptyList())

        val result = orchestrator.deliver(makeDelivery(), testPayload)

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `records PushDeliveryAttempt per endpoint`() {
        setupTransportStubs()
        val ep1 = makeEndpoint()
        val ep2 = makeEndpoint()
        whenever(endpointService.getActiveEndpoints(userId)).thenReturn(listOf(ep1, ep2))
        whenever(transport.send(any(), any(), any())).thenReturn(PushTransportResult.Success())

        orchestrator.deliver(makeDelivery(), testPayload)

        verify(attemptRepository, times(2)).save(any<PushDeliveryAttempt>())
    }

    @Test
    fun `transient failures result in Failed TRANSIENT`() {
        setupTransportStubs()
        val ep1 = makeEndpoint()
        whenever(endpointService.getActiveEndpoints(userId)).thenReturn(listOf(ep1))
        whenever(transport.send(eq(ep1), any(), any())).thenReturn(PushTransportResult.Failed(503, FailureClass.TRANSIENT, "unavailable"))

        val result = orchestrator.deliver(makeDelivery(), testPayload)

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.TRANSIENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `enriches the sent payload with the recipient's unread count for the badge`() {
        setupTransportStubs()
        val ep1 = makeEndpoint()
        whenever(endpointService.getActiveEndpoints(userId)).thenReturn(listOf(ep1))
        whenever(appBadgeCountService.countFor(user)).thenReturn(7)
        whenever(transport.send(any(), any(), any())).thenReturn(PushTransportResult.Success())

        orchestrator.deliver(makeDelivery(), testPayload)

        val captor = argumentCaptor<PushPayload>()
        verify(transport).send(eq(ep1), captor.capture(), any())
        assertEquals(7, captor.firstValue.unread)
    }

    @Test
    fun `skips the unread-count query for native-only recipients (no web endpoint)`() {
        val nativeEp = makeEndpoint(platform = PushPlatform.IOS, provider = PushProvider.APNS)
        whenever(endpointService.getActiveEndpoints(userId)).thenReturn(listOf(nativeEp))

        orchestrator.deliver(makeDelivery(), testPayload)

        // `unread` is web-only; native-only recipients must not trigger the 2 COUNT queries.
        verify(appBadgeCountService, never()).countFor(any())
    }

    @Test
    fun `unread-count failure does not block delivery (falls back to no badge count)`() {
        setupTransportStubs()
        val ep1 = makeEndpoint()
        whenever(endpointService.getActiveEndpoints(userId)).thenReturn(listOf(ep1))
        whenever(appBadgeCountService.countFor(user)).thenThrow(RuntimeException("db down"))
        whenever(transport.send(any(), any(), any())).thenReturn(PushTransportResult.Success())

        val result = orchestrator.deliver(makeDelivery(), testPayload)

        assertTrue(result is DeliveryResult.Sent)
        val captor = argumentCaptor<PushPayload>()
        verify(transport).send(eq(ep1), captor.capture(), any())
        assertNull(captor.firstValue.unread)
    }
}
