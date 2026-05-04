package com.qleex.notifications.handler

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.notifications.contact.PiiMasker
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.notifications.content.NotificationContentBuilder
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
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
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Instant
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
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(BookingEmailSmsNotificationHandler::class.java)

    override fun supportedTypes() = setOf(
        DomainEventType.BOOKING_CREATED,
        DomainEventType.BOOKING_CONFIRMED,
        DomainEventType.BOOKING_CANCELLED,
        DomainEventType.BOOKING_COMPLETED,
        DomainEventType.BOOKING_RESCHEDULED,
        DomainEventType.AUTO_COMPLETED,
        DomainEventType.REMINDER_24H,
        DomainEventType.REMINDER_1H,
        DomainEventType.REVIEW_CREATED,
    )

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant is used
    }

    /**
     * F47: rendered content captured for persistence on the delivery row so a
     * retry can dispatch the same body. Sealed shape lets [deliverChannel]
     * route SMS vs EMAIL to the right downstream service without re-rendering.
     */
    sealed interface RenderedContent {
        data class Email(val subject: String, val htmlBody: String, val plainBody: String) : RenderedContent
        data class Sms(val text: String) : RenderedContent
    }

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        try {
            if (type == DomainEventType.BOOKING_RESCHEDULED) {
                handleReschedule(payload, aggregateId)
                return
            }
            val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
            val recipients = resolveRecipients(type, data)
            for ((userId, role) in recipients) {
                val cta = deepLinkBuilder.bookingEmailCta(type, role, aggregateId)
                processDelivery(aggregateId, userId, role, type.name) { channel ->
                    when (channel) {
                        NotificationChannel.EMAIL ->
                            contentBuilder.buildEmail(type, data, role, cta)?.let { c ->
                                RenderedContent.Email(c.subject, c.htmlBody, c.plainBody)
                            }
                        NotificationChannel.SMS ->
                            contentBuilder.buildSms(type, data, role)?.let { c -> RenderedContent.Sms(c.text) }
                        else -> null
                    }
                }
            }
        } catch (e: Exception) {
            log.error("Email/SMS handler failed for {} {}: {}", type, aggregateId, e.message)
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
            processDelivery(aggregateId, userId, role, DomainEventType.BOOKING_RESCHEDULED.name) { channel ->
                when (channel) {
                    NotificationChannel.EMAIL -> {
                        val c = contentBuilder.buildRescheduleEmail(data, role, cta)
                        RenderedContent.Email(c.subject, c.htmlBody, c.plainBody)
                    }
                    NotificationChannel.SMS ->
                        contentBuilder.buildRescheduleSms(data, role)?.let { c -> RenderedContent.Sms(c.text) }
                    else -> null
                }
            }
        }
    }

    private fun processDelivery(
        aggregateId: UUID,
        userId: UUID,
        role: RecipientRole,
        eventType: String,
        renderFn: (NotificationChannel) -> RenderedContent?,
    ) {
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
        renderFn: (NotificationChannel) -> RenderedContent?,
    ) {
        val userId = user.id!!

        // Idempotency check
        if (deliveryRepository.existsByOutboxEventIdAndChannelAndUserId(aggregateId, channel, userId)) {
            log.debug("Delivery already exists, skipping: eventId={}, channel={}, userId={}", aggregateId, channel, userId)
            return
        }

        // Skip if disabled
        if (!enabled) {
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

        // F47: render content first so we can persist it on the delivery row
        // alongside the send result. A transient failure here leaves both
        // status=PENDING and the rendered body on the row, which the retry
        // processor uses to re-dispatch the same content.
        val content = renderFn(channel) ?: return // null = event/channel pair not applicable

        val delivery = NotificationDelivery(
            outboxEventId = aggregateId,
            user = user,
            channel = channel,
            eventType = eventType,
            recipient = recipient,
            maxAttempts = maxAttempts,
        )
        applyContent(delivery, content)

        val result = sendVia(channel, recipient, content, eventType)

        when (result) {
            is DeliveryResult.Sent -> {
                delivery.status = DeliveryStatus.SENT
                delivery.providerMessageId = result.providerMessageId
                delivery.sentAt = Instant.now()
                delivery.attempts = 1
            }
            is DeliveryResult.Failed -> {
                delivery.attempts = 1
                delivery.failureClass = result.failureClass
                delivery.errorMessage = result.message
                if (result.failureClass == FailureClass.PERMANENT || result.failureClass == FailureClass.INVALID_RECIPIENT) {
                    delivery.status = DeliveryStatus.FAILED
                    delivery.failedAt = Instant.now()
                } else {
                    delivery.status = DeliveryStatus.PENDING
                    delivery.nextRetryAt = calculateNextRetry(1)
                }
            }
        }

        deliveryRepository.save(delivery)
        log.info(
            "notification.delivery: channel={}, eventType={}, userId={}, recipient={}, status={}",
            channel, eventType, userId, PiiMasker.maskRecipient(recipient), delivery.status,
        )
        meterRegistry.counter("notification.delivery", "channel", channel.name, "eventType", eventType, "status", delivery.status.name).increment()
    }

    private fun applyContent(delivery: NotificationDelivery, content: RenderedContent) {
        when (content) {
            is RenderedContent.Email -> {
                delivery.subject = content.subject
                delivery.htmlBody = content.htmlBody
                delivery.plainBody = content.plainBody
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
    ): DeliveryResult = when (channel) {
        NotificationChannel.EMAIL -> {
            val email = content as RenderedContent.Email
            emailDeliveryService.send(recipient, email.subject, email.htmlBody, email.plainBody, eventType)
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
        DomainEventType.REVIEW_CREATED -> listOf(data.masterId to RecipientRole.MASTER)
        DomainEventType.REMINDER_24H, DomainEventType.REMINDER_1H -> listOf(
            data.clientId to RecipientRole.CLIENT,
            data.masterId to RecipientRole.MASTER,
        )
        else -> emptyList()
    }

    companion object {
        fun calculateNextRetry(attempts: Int): Instant {
            val delaySeconds = minOf(30L * (1L shl attempts), 3600L)
            return Instant.now().plusSeconds(delaySeconds)
        }
    }
}
