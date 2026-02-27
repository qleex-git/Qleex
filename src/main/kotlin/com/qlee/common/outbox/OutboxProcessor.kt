package com.qlee.common.outbox

import com.qlee.bot.NotificationService
import com.qlee.bot.dto.BookingNotificationData
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Instant

@Component
class OutboxProcessor(
    private val outboxRepository: OutboxRepository,
    private val notificationService: NotificationService,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(OutboxProcessor::class.java)

    @Scheduled(fixedDelayString = "\${app.scheduling.outbox-delay:5000}")
    @Transactional
    fun processEvents() {
        val events = outboxRepository.findTop100ByProcessedAtIsNullOrderByCreatedAtAsc()
        if (events.isEmpty()) return

        log.debug("Processing {} outbox events", events.size)
        for (event in events) {
            try {
                val data = objectMapper.readValue(event.payload, BookingNotificationData::class.java)
                when (event.eventType) {
                    "BOOKING_CREATED" -> notificationService.notifyMasterNewBooking(data)
                    "BOOKING_CONFIRMED" -> notificationService.notifyClientBookingConfirmed(data)
                    "BOOKING_CANCELLED" -> notificationService.notifyBookingCancelled(data)
                    "AUTO_NO_SHOW" -> notificationService.notifyAutoNoShow(data)
                    "REMINDER_24H" -> notificationService.notifyReminder(data, 24)
                    "REMINDER_1H" -> notificationService.notifyReminder(data, 1)
                    else -> log.warn("Unknown event type: {}", event.eventType)
                }
                event.processedAt = Instant.now()
                outboxRepository.save(event)
                meterRegistry.counter("outbox.processed").increment()
            } catch (e: Exception) {
                log.error("Failed to process outbox event {}: {}", event.id, e.message)
                meterRegistry.counter("outbox.failed").increment()
            }
        }
    }
}
