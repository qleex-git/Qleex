package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.dto.ReschedulePaymentAction
import com.qleex.bookings.dto.RescheduleResultDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.BookingServiceItemRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.payments.PaymentCreationService
import com.qleex.payments.PaymentFlowProperties
import com.qleex.users.entity.User
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Compound workflow: atomic cancel-old + create-new booking.
 *
 * **Owns**: Reschedule orchestration including slot revalidation, service item
 * snapshot preservation, payment delta reconciliation, event/audit emission.
 *
 * **Never**: General lifecycle transitions (confirm/complete/noShow).
 * Uses own cancel-for-reschedule semantics (not BookingLifecycleCommandService).
 *
 * **Invariant**: After success, exactly one cancelled original + one valid successor.
 */
@Service
class RescheduleCommandService(
    private val bookingRepository: BookingRepository,
    private val bookingServiceItemRepository: BookingServiceItemRepository,
    private val paymentCreationService: PaymentCreationService,
    private val outboxService: OutboxService,
    private val auditService: AuditService,
    private val slotAvailabilityService: SlotAvailabilityService,
    private val bookingReadEnrichmentService: BookingReadEnrichmentService,
    private val fundingReversalService: BookingFundingReversalService,
    private val paymentFlowProperties: PaymentFlowProperties,
    private val paymentsFlag: com.qleex.payments.PaymentsFeatureFlag,
    private val meterRegistry: MeterRegistry,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
    // Trailing-default (Spring injects the @Component; positional test constructions ending at
    // clock stay valid). feature #13 — anti-burnout daily-cap reject on the client reschedule path.
    private val bookingDailyCapGuard: BookingDailyCapGuard? = null,
    // feature #1 «Депозит по риску» — re-evaluate risk on reschedule (replaces the flat-percent TODO).
    // Trailing-default; null = app.deposit.risk.enabled off → flat percent (unchanged behaviour).
    private val depositRiskService: com.qleex.deposit.DepositRiskService? = null,
    // «Чёрный список» (F2). Trailing-nullable (Spring injects; old test ctors ending earlier stay
    // valid). A blocked client may not reschedule an existing booking with that master.
    private val clientBlockRepository: com.qleex.clientnotes.ClientBlockRepository? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun rescheduleBooking(user: User, bookingId: UUID, dto: RescheduleBookingDto): RescheduleResultDto {
        val now = Instant.now(clock)
        val booking = loadAndValidate(user, bookingId, dto, now)
        val master = booking.master
        val service = booking.service

        val (totalDurationSeconds, totalPriceKopecks, oldServiceItems) = snapshotServiceItems(booking)

        // Assert new slot BEFORE cancelling old booking to avoid losing slot on failure.
        // Exclude the current booking from overlap check — it will be cancelled next.
        val endsAt = dto.startsAt.plusSeconds(totalDurationSeconds)
        // salonMaster: a salon booking must be re-validated against the SALON MASTER's
        // calendar (the successor row keeps the same salon master), not the owner's.
        slotAvailabilityService.assertBookable(
            master, dto.startsAt, endsAt,
            excludeBookingId = booking.id, salonMaster = booking.salonMaster,
        )
        // feature #13 — anti-burnout daily cap (client shield). Exclude this booking so a same-day
        // reschedule nets zero; only a reschedule INTO a different already-full day is rejected.
        bookingDailyCapGuard?.assertWithinDailyCap(master, dto.startsAt, excludeBookingId = booking.id)

        // feature #1 — re-evaluate deposit risk for the NEW slot BEFORE cancelling the original, so this
        // reschedule's own cancellation can't feed back into the client's reputation counts. No-op (null)
        // when the flag is off → the successor keeps the flat percent.
        val depositRisk = depositRiskService?.evaluate(requireNotNull(user.id), requireNotNull(master.id), dto.startsAt)

        val isLate = cancelOriginalForReschedule(booking, master, now)

        val newBooking = createReplacementBooking(
            user, booking, master, service, dto, dto.startsAt.plusSeconds(totalDurationSeconds), totalPriceKopecks, oldServiceItems, depositRisk,
        )

        val depositResult = initiateFunding(newBooking)

        emitRescheduledEvent(booking, newBooking, service, oldServiceItems, master, user, isLate)

        return buildResult(booking, newBooking, depositResult, isLate)
    }

    // ── Private steps ────────────────────────────────────────────────────────

    private fun loadAndValidate(
        user: User,
        bookingId: UUID,
        dto: RescheduleBookingDto,
        now: Instant,
    ): Booking {
        val booking = bookingRepository.findByIdForUpdate(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }

        if (booking.client.id != user.id) throw NotFoundException("Запись не найдена")

        // «Чёрный список» (F2): a blocked client cannot keep moving an existing booking with this
        // master (blocking does not auto-cancel their bookings, mirroring PAUSED, but it must stop
        // them choosing new times). Same message/behaviour as the createBooking gate.
        if (clientBlockRepository?.existsByMasterIdAndClientId(booking.master.id!!, user.id!!) == true) {
            throw BusinessRuleException("Запись к этому мастеру недоступна")
        }

        if (booking.status !in listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED)) {
            throw BusinessRuleException("Невозможно перенести запись со статусом ${booking.status}")
        }

        if (booking.rescheduleCount >= BookingService.MAX_RESCHEDULES) {
            throw BusinessRuleException(
                "Достигнут лимит переносов (${BookingService.MAX_RESCHEDULES})",
                com.qleex.common.response.ErrorCode.MAX_RESCHEDULES_REACHED,
            )
        }

        if (dto.startsAt == booking.startsAt) {
            throw BusinessRuleException("Выберите другое время для переноса")
        }

        val master = booking.master
        validateBookingLeadTime(dto.startsAt, master, now)
        if (!master.isActive) throw BusinessRuleException("Мастер неактивен")
        if (master.user.status != com.qleex.users.enums.UserStatus.ACTIVE) {
            throw BusinessRuleException("Мастер недоступен для записи")
        }

        val service = booking.service
        if (!service.isActive) throw BusinessRuleException("Услуга неактивна")

        return booking
    }

    private fun validateBookingLeadTime(
        startsAt: Instant,
        master: com.qleex.masters.entity.MasterProfile,
        now: Instant,
    ) {
        val minAt = now.plus(master.minAdvanceMinutes.toLong(), ChronoUnit.MINUTES)
        if (startsAt.isBefore(minAt))
            throw BusinessRuleException("Запись доступна не менее чем за ${master.minAdvanceMinutes} мин")
        val maxAt = now.plus(master.maxAdvanceDays.toLong(), ChronoUnit.DAYS)
        if (startsAt.isAfter(maxAt))
            throw BusinessRuleException("Запись доступна не более чем за ${master.maxAdvanceDays} дн. вперёд")
    }

    private data class ServiceItemSnapshot(
        val totalDurationSeconds: Long,
        val totalPriceKopecks: Long,
        val items: List<BookingServiceItem>,
    )

    private fun snapshotServiceItems(booking: Booking): ServiceItemSnapshot {
        val oldServiceItems = bookingServiceItemRepository.findAllByBookingIdOrderBySortOrder(booking.id!!)
        val totalDurationSeconds = if (oldServiceItems.isNotEmpty()) {
            oldServiceItems.sumOf { it.durationMinutes } * 60L
        } else {
            booking.service.durationMinutes * 60L
        }
        val totalPriceKopecks = if (oldServiceItems.isNotEmpty()) {
            oldServiceItems.sumOf { it.priceKopecks }
        } else {
            booking.service.priceKopecks
        }
        return ServiceItemSnapshot(totalDurationSeconds, totalPriceKopecks, oldServiceItems)
    }

    /**
     * Cancels the original booking and processes the payment action if not a late cancellation.
     * Returns true if the cancellation was late.
     */
    private fun cancelOriginalForReschedule(
        booking: Booking,
        master: com.qleex.masters.entity.MasterProfile,
        now: Instant,
    ): Boolean {
        val isLate = Duration.between(now, booking.startsAt).toHours() < master.cancellationWindowHours
        booking.status = BookingStatus.CANCELLED
        booking.cancelledBy = CancelledBy.CLIENT
        booking.cancelReason = "Перенос записи"
        booking.isLateCancellation = isLate
        booking.cancelledAt = now
        booking.updatedAt = now
        bookingRepository.save(booking)

        fundingReversalService.reverseAll(booking, CancelledBy.CLIENT, isLate)

        return isLate
    }

    private fun createReplacementBooking(
        user: User,
        oldBooking: Booking,
        master: com.qleex.masters.entity.MasterProfile,
        service: com.qleex.masters.entity.MasterService,
        dto: RescheduleBookingDto,
        endsAt: Instant,
        totalPriceKopecks: Long,
        oldServiceItems: List<BookingServiceItem>,
        depositRisk: com.qleex.deposit.DepositRiskDecision?,
    ): Booking {
        val autoConfirm = service.autoConfirm
        val newBooking = try {
            bookingRepository.saveAndFlush(
                Booking(
                    client = user,
                    master = master,
                    service = service,
                    startsAt = dto.startsAt,
                    endsAt = endsAt,
                    status = if (autoConfirm) BookingStatus.CONFIRMED else BookingStatus.PENDING,
                    source = com.qleex.bookings.enums.BookingSource.REBOOK,
                    paymentMode = oldBooking.paymentMode,
                    servicePriceSnapshotKopecks = totalPriceKopecks,
                    // feature #1 — carry the re-evaluated risk onto the successor (was a flat-percent
                    // TODO). depositRisk is null when the flag is off → flat percent, behaviour unchanged.
                    // The charge itself stays gated by app.payments.enabled.
                    depositPercentSnapshot = depositRisk?.recommendedDepositPercent ?: paymentFlowProperties.depositPercent,
                    riskLevel = depositRisk?.riskLevel,
                    depositRequired = depositRisk?.depositRequired,
                    recommendedDepositPercent = depositRisk?.recommendedDepositPercent,
                    rescheduleCount = oldBooking.rescheduleCount + 1,
                    bookingNumber = bookingRepository.nextBookingNumber(),
                    // Carry the salon master onto the successor. Without this a rescheduled
                    // salon booking silently detached from the salon master: it vanished from
                    // that master's calendar, stopped being covered by the
                    // `no_salon_master_double_booking` EXCLUDE, and the slot it was validated
                    // against (the salon master's, see assertBookable above) was not the one
                    // it ended up occupying.
                ).also {
                    it.salonMaster = oldBooking.salonMaster
                    // Carry the salon RESOURCE too (V87) — same reason as salonMaster above.
                    // Without it a rescheduled booking silently dropped its room: it fell into
                    // «Без ресурса», freed the room, and stopped being covered by the
                    // `no_resource_double_booking` EXCLUDE. Drag-to-reschedule is the primary
                    // salon-calendar gesture, so this was a routine data-loss path.
                    it.salonResource = oldBooking.salonResource
                }
            )
        } catch (ex: DataIntegrityViolationException) {
            // Resource-specific message when only the room is the conflict (master is free);
            // otherwise the generic time message. isResourceOverlapViolation ⊂ isOverlapViolation.
            if (BookingConstraintHelper.isResourceOverlapViolation(ex))
                throw BusinessRuleException("Ресурс занят в это время")
            if (BookingConstraintHelper.isOverlapViolation(ex))
                throw BusinessRuleException("Это время уже занято. Попробуйте другой слот")
            throw ex
        }

        oldServiceItems.forEach { item ->
            newBooking.serviceItems.add(
                BookingServiceItem(
                    booking = newBooking, service = item.service,
                    serviceName = item.serviceName,
                    priceKopecks = item.priceKopecks,
                    durationMinutes = item.durationMinutes,
                    sortOrder = item.sortOrder,
                )
            )
        }
        if (newBooking.serviceItems.isNotEmpty()) {
            bookingRepository.save(newBooking)
        }

        return newBooking
    }

    private fun initiateFunding(newBooking: Booking) =
        if (paymentsFlag.isEnabled) {
            paymentCreationService.initiateDeposit(newBooking)
        } else {
            com.qleex.payments.InitiateDepositResult(UUID.randomUUID(), null)
        }

    private fun emitRescheduledEvent(
        oldBooking: Booking,
        newBooking: Booking,
        service: com.qleex.masters.entity.MasterService,
        oldServiceItems: List<BookingServiceItem>,
        master: com.qleex.masters.entity.MasterProfile,
        user: User,
        isLate: Boolean,
    ) {
        val serviceName = if (oldServiceItems.size > 1) {
            oldServiceItems.joinToString(", ") { it.serviceName }
        } else {
            service.name
        }
        val rescheduleData = RescheduleEventData(
            oldBookingId = oldBooking.id!!,
            newBookingId = newBooking.id!!,
            oldStartsAt = oldBooking.startsAt,
            newStartsAt = newBooking.startsAt,
            oldEndsAt = oldBooking.endsAt,
            newEndsAt = newBooking.endsAt,
            serviceId = service.id!!,
            masterChatId = master.user.telegramMasterChatId,
            clientChatId = user.telegramClientChatId,
            masterId = master.user.id!!,
            clientId = user.id!!,
            masterDisplayName = master.displayName,
            serviceName = serviceName,
            masterTimezone = master.timezone,
            wasRefunded = !isLate,
            rescheduleCount = newBooking.rescheduleCount,
            priceKopecks = newBooking.servicePriceSnapshotKopecks,
            paymentMode = newBooking.paymentMode,
            depositPercent = newBooking.depositPercentSnapshot,
            bookingNumber = BookingNumberFormatter.format(newBooking.bookingNumber),
        )
        outboxService.publish(DomainEvent.BookingRescheduled(newBooking.id!!, rescheduleData))
        meterRegistry.counter("bookings.rescheduled").increment()

        auditService.log(
            "BOOKING_RESCHEDULED", user.id, "BOOKING", newBooking.id.toString(),
            objectMapper.writeValueAsString(
                mapOf(
                    "oldBookingId" to oldBooking.id,
                    "oldStartsAt" to oldBooking.startsAt,
                    "newStartsAt" to newBooking.startsAt,
                    "refunded" to !isLate,
                    "rescheduleCount" to newBooking.rescheduleCount,
                ),
            ),
        )
    }

    private fun buildResult(
        oldBooking: Booking,
        newBooking: Booking,
        depositResult: com.qleex.payments.InitiateDepositResult,
        isLate: Boolean,
    ): RescheduleResultDto {
        val hasDeposit = depositResult.confirmationUrl != null
        val paymentAction = when {
            !hasDeposit && !isLate -> ReschedulePaymentAction.NONE
            !isLate -> ReschedulePaymentAction.REFUNDED_AND_RECHARGED
            else -> ReschedulePaymentAction.RETAINED_AND_RECHARGED
        }
        val depositMessage = when (paymentAction) {
            ReschedulePaymentAction.NONE -> "Депозит не требуется"
            ReschedulePaymentAction.REFUNDED_AND_RECHARGED -> "Депозит за прежнюю запись будет возвращён. Возврат обычно занимает 1–3 рабочих дня."
            ReschedulePaymentAction.RETAINED_AND_RECHARGED -> "Депозит за прежнюю запись не возвращается (поздний перенос). Потребуется новый депозит."
        }

        return RescheduleResultDto(
            newBooking = bookingReadEnrichmentService.assembleDto(newBooking, depositConfirmationUrl = depositResult.confirmationUrl),
            paymentAction = paymentAction,
            depositMessage = depositMessage,
            refundExpected = paymentAction == ReschedulePaymentAction.REFUNDED_AND_RECHARGED,
            requiresNewDeposit = paymentAction != ReschedulePaymentAction.NONE,
        )
    }
}
