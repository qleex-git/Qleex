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
        // #12 Инкр.2 — a no-show also frees the slot for that day; re-offer it to the waitlist.
        DomainEventType.BOOKING_NO_SHOW,
        DomainEventType.BOOKING_RESCHEDULED,
    )

    override fun handle(type: DomainEventType, payload: String) {
        // 3-arg variant preferred
    }

    override fun handle(type: DomainEventType, payload: String, aggregateId: UUID) {
        try {
            when (type) {
                // A freed slot (cancellation OR no-show) is re-offered to that day's waitlist.
                DomainEventType.BOOKING_CANCELLED -> handleFreedSlot(payload, "BOOKING_CANCELLED")
                DomainEventType.BOOKING_NO_SHOW -> handleFreedSlot(payload, "BOOKING_NO_SHOW")
                DomainEventType.BOOKING_RESCHEDULED -> handleReschedule(payload)
                else -> {}
            }
        } catch (e: Exception) {
            // Log the full stack trace (not just e.message) so a wrapped/transient failure that
            // silently skips waitlist evaluation for this cancellation/no-show is diagnosable.
            log.error("Failed to handle waitlist event {} {}", type, aggregateId, e)
        }
    }

    /** A slot freed by a cancellation OR a no-show — re-offer that day to the waitlist. */
    private fun handleFreedSlot(payload: String, reason: String) {
        val data = objectMapper.readValue(payload, BookingNotificationData::class.java)
        val masterProfile = masterProfileRepository.findByUserId(data.masterId) ?: return
        val zone = try { ZoneId.of(data.masterTimezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val date = data.startsAt.atZone(zone).toLocalDate()
        waitlistService.evaluateWaitlistForDate(masterProfile.id!!, date, reason)
    }

    private fun handleReschedule(payload: String) {
        val data = objectMapper.readValue(payload, RescheduleEventData::class.java)
        val masterProfile = masterProfileRepository.findByUserId(data.masterId) ?: return
        val zone = try { ZoneId.of(data.masterTimezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val oldDate = data.oldStartsAt.atZone(zone).toLocalDate()
        waitlistService.evaluateWaitlistForDate(masterProfile.id!!, oldDate, "BOOKING_RESCHEDULED")
    }
}
