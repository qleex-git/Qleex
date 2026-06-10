package com.qleex.notifications.handler

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.preferences.NotificationPreferenceService
import com.qleex.notifications.push.PushDeliveryOrchestrator
import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.content.PushContentBuilder
import com.qleex.notifications.push.payload.PushNavigation
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class BookingPushNotificationHandlerTest {

    @Mock lateinit var deliveryRepository: NotificationDeliveryRepository

    @Mock lateinit var preferenceService: NotificationPreferenceService

    @Mock lateinit var pushContentBuilder: PushContentBuilder

    @Mock lateinit var pushOrchestrator: PushDeliveryOrchestrator

    @Mock lateinit var userRepository: UserRepository

    private val objectMapper = ObjectMapper()
    private val meterRegistry = SimpleMeterRegistry()
    private val pushProperties = WebPushProperties(enabled = true)
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-21T12:00:00Z"), ZoneOffset.UTC)

    private lateinit var handler: BookingPushNotificationHandler

    private val masterId = UUID.randomUUID()
    private val clientId = UUID.randomUUID()
    private val bookingId = UUID.randomUUID()

    private val masterUser = User(role = Role.MASTER).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, masterId)
    }
    private val clientUser = User(role = Role.CLIENT).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, clientId)
    }

    @BeforeEach
    fun setUp() {
        handler = BookingPushNotificationHandler(
            deliveryRepository, preferenceService, pushContentBuilder,
            pushOrchestrator, userRepository, objectMapper, meterRegistry, pushProperties, clock,
        )
    }

    private fun bookingData(cancelledBy: CancelledBy? = null) = BookingNotificationData(
        masterChatId = 123L,
        clientChatId = 456L,
        masterId = masterId,
        clientId = clientId,
        masterDisplayName = "Мария",
        serviceName = "Стрижка",
        startsAt = Instant.parse("2026-03-20T10:00:00Z"),
        cancelledBy = cancelledBy,
        masterTimezone = "Europe/Moscow",
        priceKopecks = 200000,
        bookingId = bookingId,
    )

    private val testPushPayload = PushPayload(
        title = "Новая запись",
        body = "Стрижка",
        collapseKey = "booking-$bookingId",
        navigation = PushNavigation(entityType = "BOOKING", entityId = bookingId.toString(), webUrl = "/bookings"),
    )

    @Test
    fun `BOOKING_CREATED delivers to master`() {
        val data = bookingData()
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), eq(NotificationChannel.PUSH), eq(masterId)))
            .thenReturn(false)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.PUSH)).thenReturn(true)
        whenever(userRepository.findById(masterId)).thenReturn(Optional.of(masterUser))
        whenever(pushContentBuilder.buildBookingPush(any(), any(), any(), any())).thenReturn(testPushPayload)
        whenever(pushOrchestrator.deliver(any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CREATED, objectMapper.writeValueAsString(data), bookingId)

        verify(pushOrchestrator).deliver(any(), eq(testPushPayload))
        verify(deliveryRepository).save(argThat<NotificationDelivery> {
            channel == NotificationChannel.PUSH && recipient == "push:$masterId"
        })
    }

    @Test
    fun `BOOKING_CONFIRMED delivers to client`() {
        val data = bookingData()
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), eq(NotificationChannel.PUSH), eq(clientId)))
            .thenReturn(false)
        whenever(preferenceService.isChannelEnabled(clientId, NotificationChannel.PUSH)).thenReturn(true)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(clientUser))
        whenever(pushContentBuilder.buildBookingPush(any(), any(), any(), any())).thenReturn(testPushPayload)
        whenever(pushOrchestrator.deliver(any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CONFIRMED, objectMapper.writeValueAsString(data), bookingId)

        verify(pushOrchestrator).deliver(any(), eq(testPushPayload))
    }

    @Test
    fun `preference disabled creates SKIPPED delivery`() {
        val data = bookingData()
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), eq(NotificationChannel.PUSH), eq(masterId)))
            .thenReturn(false)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.PUSH)).thenReturn(false)
        whenever(userRepository.findById(masterId)).thenReturn(Optional.of(masterUser))
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CREATED, objectMapper.writeValueAsString(data), bookingId)

        verify(pushOrchestrator, never()).deliver(any(), any())
        verify(deliveryRepository).save(argThat<NotificationDelivery> {
            status == com.qleex.notifications.enums.DeliveryStatus.SKIPPED
        })
    }

    @Test
    fun `duplicate event is skipped via idempotency check`() {
        val data = bookingData()
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), eq(NotificationChannel.PUSH), eq(masterId)))
            .thenReturn(true)

        handler.handle(DomainEventType.BOOKING_CREATED, objectMapper.writeValueAsString(data), bookingId)

        verify(pushOrchestrator, never()).deliver(any(), any())
        verify(deliveryRepository, never()).save(any<NotificationDelivery>())
    }

    @Test
    fun `null bookingId in payload is skipped — never falls back to the outbox event id`() {
        // Regression guard: the 3rd handle() arg is the OUTBOX EVENT id, not a booking
        // id. A null payload bookingId must NOT become the deep-link target (it would
        // 404 at /bookings?open=<id>) — the handler skips instead.
        val outboxEventId = UUID.randomUUID()
        val data = bookingData().copy(bookingId = null)

        handler.handle(DomainEventType.BOOKING_CREATED, objectMapper.writeValueAsString(data), outboxEventId)

        verify(pushOrchestrator, never()).deliver(any(), any())
        verify(deliveryRepository, never()).save(any<NotificationDelivery>())
        verifyNoInteractions(pushContentBuilder)
    }

    @Test
    fun `disabled push properties skips everything`() {
        val disabledHandler = BookingPushNotificationHandler(
            deliveryRepository, preferenceService, pushContentBuilder,
            pushOrchestrator, userRepository, objectMapper, meterRegistry,
            WebPushProperties(enabled = false), clock,
        )
        val data = bookingData()

        disabledHandler.handle(DomainEventType.BOOKING_CREATED, objectMapper.writeValueAsString(data), bookingId)

        verifyNoInteractions(pushOrchestrator, deliveryRepository)
    }
}
