package com.qleex.bookings.recurring

import com.qleex.audit.AuditService
import com.qleex.bookings.recurring.dto.MasterRecurringBookingDto
import com.qleex.bookings.recurring.dto.RecurringBookingOptions
import com.qleex.bookings.recurring.entity.RecurringBooking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * T1.3 — master entry point for recurring series (the prior flow was client-only). A master sets up
 * a series for one of THEIR existing clients (an off-platform client they logged, or a regular one),
 * reusing [RecurringBookingService.createSeries] (which keeps the MAX_ACTIVE_SERIES cap + interval
 * validation + outbox event). Ownership: the client must have a booking history with this master, or
 * be this master's own STUB.
 */
@Service
class MasterRecurringBookingService(
    private val recurringBookingService: RecurringBookingService,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val userRepository: com.qleex.users.repository.UserRepository,
    private val bookingRepository: BookingRepository,
    private val auditService: AuditService,
) {

    @Transactional
    fun createForClient(masterUser: User, dto: MasterRecurringBookingDto): RecurringBooking {
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id) { "master not persisted" })
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id)

        val client = userRepository.findById(dto.clientId).orElseThrow { NotFoundException("Клиент не найден") }
        // Ownership: a booking with this master, OR a live client THIS master created. created_by
        // persists through promotion (STUB→REGISTERED) → don't require STUB.
        val ownsClient = bookingRepository.existsByMasterIdAndClientId(masterId, dto.clientId) ||
            (client.createdByMasterId == masterId && client.mergedIntoUserId == null)
        if (!ownsClient) throw NotFoundException("Клиент не найден")

        val service = masterServiceRepository.findByIdAndMasterId(dto.serviceId, masterId)
            ?: throw NotFoundException("Услуга не найдена")

        val series = recurringBookingService.createSeries(
            client = client,
            master = master,
            service = service,
            startsAt = dto.startsAt,
            options = RecurringBookingOptions(intervalWeeks = dto.intervalWeeks, endsOn = dto.endsOn),
        )

        // createSeries audits with the client as actor; add the master-actor trail (who set it up).
        auditService.log(
            action = "RECURRING_BOOKING_CREATED_BY_MASTER",
            actorId = masterUser.id,
            entityType = "RECURRING_BOOKING",
            entityId = requireNotNull(series.id) { "persisted recurring booking has no id" }.toString(),
        )
        return series
    }
}
