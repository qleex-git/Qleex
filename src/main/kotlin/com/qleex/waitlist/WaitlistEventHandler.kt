package com.qleex.waitlist

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.masters.repository.MasterProfileRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.ZoneId
import java.util.UUID

@Component
class WaitlistEventHandler(
    private val waitlistService: WaitlistService,
    private val masterProfileRepository: MasterProfileRepository,
    private val objectMapper: ObjectMapper,
) : DomainEventHandler {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedTypes() = setOf(
        DomainEventType.BOOKING_CANCELLED,
        DomainEventType.BOOKING_RESCHEDULED,
    )

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant preferred
    }

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        try {
            when (type) {
                DomainEventType.BOOKING_CANCELLED -> handleCancellation(payload)
                DomainEventType.BOOKING_RESCHEDULED -> handleReschedule(payload)
                else -> {}
            }
        } catch (e: Exception) {
            log.error("Failed to handle waitlist event {} {}: {}", type, aggregateId, e.message)
        }
    }

    private fun handleCancellation(payload: String) {
        val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
        val masterProfile = masterProfileRepository.findByUserId(data.masterId) ?: return
        val zone = try { ZoneId.of(data.masterTimezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val date = data.startsAt.atZone(zone).toLocalDate()
        waitlistService.evaluateWaitlistForDate(masterProfile.id!!, date, "BOOKING_CANCELLED")
    }

    private fun handleReschedule(payload: String) {
        val data = objectMapper.readValue(payload, RescheduleEventData::class.java)
        val masterProfile = masterProfileRepository.findByUserId(data.masterId) ?: return
        val zone = try { ZoneId.of(data.masterTimezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val oldDate = data.oldStartsAt.atZone(zone).toLocalDate()
        waitlistService.evaluateWaitlistForDate(masterProfile.id!!, oldDate, "BOOKING_RESCHEDULED")
    }
}
