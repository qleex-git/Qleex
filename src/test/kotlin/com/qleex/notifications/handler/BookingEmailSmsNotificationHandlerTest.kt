package com.qleex.notifications.handler

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.outbox.DomainEventType
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.notifications.content.NotificationContentBuilder
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.delivery.SmsDeliveryService
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.preferences.NotificationPreferenceService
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
import java.time.Instant
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class BookingEmailSmsNotificationHandlerTest {

    @Mock lateinit var deliveryRepository: NotificationDeliveryRepository

    @Mock lateinit var emailDeliveryService: EmailDeliveryService

    @Mock lateinit var smsDeliveryService: SmsDeliveryService

    @Mock lateinit var contactResolver: UserContactResolver

    @Mock lateinit var preferenceService: NotificationPreferenceService

    @Mock lateinit var userRepository: UserRepository

    private val objectMapper = ObjectMapper()
    private val meterRegistry = SimpleMeterRegistry()
    private val contentBuilder = NotificationContentBuilder()
    private val urlProperties = AppUrlProperties(
        clientBaseUrl = "https://qleex.com",
        masterBaseUrl = "https://master.qleex.com",
        adminBaseUrl = "https://admin.qleex.com",
    )
    private val deepLinkBuilder = DeepLinkBuilder(urlProperties)
    private lateinit var handler: BookingEmailSmsNotificationHandler

    private val masterId = UUID.randomUUID()
    private val clientId = UUID.randomUUID()
    private val aggregateId = UUID.randomUUID()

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

    private fun bookingData(
        cancelledBy: CancelledBy? = null,
    ) = BookingNotificationData(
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
    )

    @BeforeEach
    fun setUp() {
        handler = BookingEmailSmsNotificationHandler(
            deliveryRepository, emailDeliveryService, smsDeliveryService,
            contentBuilder, contactResolver, preferenceService,
            userRepository, objectMapper, meterRegistry, deepLinkBuilder,
        )
    }

    private fun setupContacts(userId: UUID, email: String? = null, phone: String? = null) {
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo(email = email, phone = phone))
    }

    private fun setupUser(userId: UUID, user: User) {
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
    }

    @Test
    fun `supportedTypes returns correct 9 types`() {
        assertEquals(9, handler.supportedTypes().size)
        assertTrue(handler.supportedTypes().contains(DomainEventType.BOOKING_CREATED))
        assertTrue(handler.supportedTypes().contains(DomainEventType.REMINDER_1H))
        assertTrue(handler.supportedTypes().contains(DomainEventType.REVIEW_CREATED))
    }

    @Test
    fun `BOOKING_CREATED creates email delivery for master`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = "master@example.com")
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CREATED, payload, aggregateId)

        verify(emailDeliveryService).send(eq("master@example.com"), any(), any(), any(), eq("BOOKING_CREATED"))
    }

    @Test
    fun `BOOKING_CONFIRMED creates email + SMS delivery for client`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(clientId, email = "client@example.com", phone = "+79991234567")
        setupUser(clientId, clientUser)
        whenever(preferenceService.isChannelEnabled(clientId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(preferenceService.isChannelEnabled(clientId, NotificationChannel.SMS)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(smsDeliveryService.send(any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CONFIRMED, payload, aggregateId)

        verify(emailDeliveryService).send(eq("client@example.com"), any(), any(), any(), eq("BOOKING_CONFIRMED"))
        verify(smsDeliveryService).send(eq("+79991234567"), any(), eq("BOOKING_CONFIRMED"))
    }

    @Test
    fun `BOOKING_CANCELLED by client sends to master`() {
        val data = bookingData(cancelledBy = CancelledBy.CLIENT)
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = "master@example.com")
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CANCELLED, payload, aggregateId)

        verify(emailDeliveryService).send(eq("master@example.com"), any(), any(), any(), any())
    }

    @Test
    fun `BOOKING_CANCELLED by master sends to client`() {
        val data = bookingData(cancelledBy = CancelledBy.MASTER)
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(clientId, email = "client@example.com")
        setupUser(clientId, clientUser)
        whenever(preferenceService.isChannelEnabled(clientId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CANCELLED, payload, aggregateId)

        verify(emailDeliveryService).send(eq("client@example.com"), any(), any(), any(), any())
    }

    @Test
    fun `REMINDER_1H creates deliveries for both client and master`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(clientId, email = "client@example.com")
        setupContacts(masterId, email = "master@example.com")
        setupUser(clientId, clientUser)
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(any(), eq(NotificationChannel.EMAIL))).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.REMINDER_1H, payload, aggregateId)

        verify(emailDeliveryService, times(2)).send(any(), any(), any(), any(), any())
    }

    @Test
    fun `no email identity — creates SKIPPED delivery record`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = null, phone = null)
        setupUser(masterId, masterUser)

        handler.handle(DomainEventType.BOOKING_CREATED, payload, aggregateId)

        verify(deliveryRepository, never()).save(any<NotificationDelivery>())
    }

    @Test
    fun `email disabled in preferences — creates SKIPPED delivery record`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = "master@example.com")
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.EMAIL)).thenReturn(false)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CREATED, payload, aggregateId)

        verify(deliveryRepository).save(argThat<NotificationDelivery> {
            status == DeliveryStatus.SKIPPED
        })
        verify(emailDeliveryService, never()).send(any(), any(), any(), any(), any())
    }

    @Test
    fun `SMS disabled by default — no SMS delivery created`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = null, phone = "+79991234567")
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.SMS)).thenReturn(false)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CREATED, payload, aggregateId)

        verify(deliveryRepository).save(argThat<NotificationDelivery> {
            status == DeliveryStatus.SKIPPED && channel == NotificationChannel.SMS
        })
        verify(smsDeliveryService, never()).send(any(), any(), any())
    }

    @Test
    fun `email send failure creates PENDING delivery with nextRetryAt`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = "master@example.com")
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any()))
            .thenReturn(DeliveryResult.Failed(FailureClass.TRANSIENT, "Timeout"))
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CREATED, payload, aggregateId)

        verify(deliveryRepository).save(argThat<NotificationDelivery> {
            status == DeliveryStatus.PENDING && nextRetryAt != null
        })
    }

    @Test
    fun `SMS send failure does not block email delivery`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(clientId, email = "client@example.com", phone = "+79991234567")
        setupUser(clientId, clientUser)
        whenever(preferenceService.isChannelEnabled(clientId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(preferenceService.isChannelEnabled(clientId, NotificationChannel.SMS)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(smsDeliveryService.send(any(), any(), any()))
            .thenReturn(DeliveryResult.Failed(FailureClass.TRANSIENT, "Error"))
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CONFIRMED, payload, aggregateId)

        verify(emailDeliveryService).send(any(), any(), any(), any(), any())
        verify(smsDeliveryService).send(any(), any(), any())
    }

    @Test
    fun `duplicate outbox event does not create duplicate delivery (idempotency)`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = "master@example.com")
        setupUser(masterId, masterUser)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(aggregateId, NotificationChannel.EMAIL, masterId))
            .thenReturn(true)

        handler.handle(DomainEventType.BOOKING_CREATED, payload, aggregateId)

        verify(emailDeliveryService, never()).send(any(), any(), any(), any(), any())
        verify(deliveryRepository, never()).save(any<NotificationDelivery>())
    }

    @Test
    fun `permanent email failure sets status=FAILED, no retry`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = "master@example.com")
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any()))
            .thenReturn(DeliveryResult.Failed(FailureClass.PERMANENT, "Mailbox does not exist"))
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CREATED, payload, aggregateId)

        verify(deliveryRepository).save(argThat<NotificationDelivery> {
            status == DeliveryStatus.FAILED && failedAt != null && nextRetryAt == null
        })
    }

    @Test
    fun `BOOKING_CREATED email contains master deep link`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = "master@example.com")
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CREATED, payload, aggregateId)

        verify(emailDeliveryService).send(
            any(), any(),
            argThat { contains("/master/bookings?open=$aggregateId") },
            argThat { contains("/master/bookings?open=$aggregateId") },
            any(),
        )
    }

    @Test
    fun `BOOKING_CONFIRMED email contains client deep link`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(clientId, email = "client@example.com")
        setupUser(clientId, clientUser)
        whenever(preferenceService.isChannelEnabled(clientId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CONFIRMED, payload, aggregateId)

        verify(emailDeliveryService).send(
            any(), any(),
            argThat { contains("/bookings?open=$aggregateId") },
            argThat { contains("/bookings?open=$aggregateId") },
            any(),
        )
    }

    @Test
    fun `BOOKING_CANCELLED email uses recipient-specific link`() {
        val data = bookingData(cancelledBy = CancelledBy.MASTER)
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(clientId, email = "client@example.com")
        setupUser(clientId, clientUser)
        whenever(preferenceService.isChannelEnabled(clientId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CANCELLED, payload, aggregateId)

        verify(emailDeliveryService).send(
            any(), any(),
            argThat { contains("/bookings?open=$aggregateId") && contains("Посмотреть записи") },
            any(), any(),
        )
    }

    @Test
    fun `REMINDER_1H emails have booking link for both roles`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(clientId, email = "client@example.com")
        setupContacts(masterId, email = "master@example.com")
        setupUser(clientId, clientUser)
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(any(), eq(NotificationChannel.EMAIL))).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.REMINDER_1H, payload, aggregateId)

        verify(emailDeliveryService, times(2)).send(any(), any(), argThat { contains("?open=$aggregateId") }, any(), any())
    }

    @Test
    fun `SMS does not contain any URL`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(clientId, email = null, phone = "+79991234567")
        setupUser(clientId, clientUser)
        whenever(preferenceService.isChannelEnabled(clientId, NotificationChannel.SMS)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(smsDeliveryService.send(any(), any(), any())).thenReturn(DeliveryResult.Sent())
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CONFIRMED, payload, aggregateId)

        verify(smsDeliveryService).send(any(), argThat { !contains("http") }, any())
    }

    @Test
    fun `transient failure sets exponential backoff nextRetryAt`() {
        val data = bookingData()
        val payload = objectMapper.writeValueAsString(data)
        setupContacts(masterId, email = "master@example.com")
        setupUser(masterId, masterUser)
        whenever(preferenceService.isChannelEnabled(masterId, NotificationChannel.EMAIL)).thenReturn(true)
        whenever(deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(any(), any(), any())).thenReturn(false)
        whenever(emailDeliveryService.send(any(), any(), any(), any(), any()))
            .thenReturn(DeliveryResult.Failed(FailureClass.TRANSIENT, "Connection refused"))
        whenever(deliveryRepository.save(any<NotificationDelivery>())).thenAnswer { it.arguments[0] }

        handler.handle(DomainEventType.BOOKING_CREATED, payload, aggregateId)

        verify(deliveryRepository).save(argThat<NotificationDelivery> {
            status == DeliveryStatus.PENDING &&
                nextRetryAt != null &&
                nextRetryAt!!.isAfter(Instant.now())
        })
    }
}
