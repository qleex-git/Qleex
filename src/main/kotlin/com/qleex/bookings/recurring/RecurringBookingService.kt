package com.qleex.bookings.recurring

import com.qleex.audit.AuditService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.entity.BookingServiceItem
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.recurring.dto.RecurringBookingDto
import com.qleex.bookings.recurring.dto.RecurringBookingOptions
import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bookings.recurring.entity.RecurringBooking
import com.qleex.bookings.recurring.enums.RecurringBookingStatus
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bookings.recurring.enums.SeriesCancelledBy
import com.qleex.bookings.recurring.repository.RecurringBookingRepository
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.DayAvailability
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.masters.resolveDayAvailability
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.enums.PaymentMode
import com.qleex.users.entity.User
import com.qleex.users.enums.UserStatus
import org.slf4j.LoggerFactory
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Service
class RecurringBookingService(
    private val recurringBookingRepository: RecurringBookingRepository,
    private val bookingRepository: BookingRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val outboxService: OutboxService,
    private val auditService: AuditService,
    private val paymentFlowProperties: PaymentFlowProperties,
    private val occurrenceWriter: RecurringOccurrenceWriter,
    private val clock: Clock,
    // «Чёрный список» (F2). Trailing-nullable (Spring injects; old test ctors stay valid). When the
    // master blocks the series' client, the series stops — otherwise the scheduler would keep minting
    // bookings for a client the master already refused, exactly the repeat-offender case block targets.
    private val clientBlockRepository: com.qleex.clientnotes.ClientBlockRepository? = null,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    companion object {
        const val NO_SHOW_BLOCK_WINDOW_DAYS = 30L
        const val MAX_NO_SHOWS = 3
    }

    @Transactional
    fun createSeries(
        client: User,
        master: MasterProfile,
        service: MasterService,
        startsAt: Instant,
        options: RecurringBookingOptions,
    ): RecurringBooking {
        if (options.intervalWeeks !in 1..4) {
            throw BusinessRuleException("Интервал должен быть от 1 до 4 недель")
        }

        val activeCount = recurringBookingRepository.countByClientIdAndStatus(
            client.id!!, RecurringBookingStatus.ACTIVE,
        )
        if (activeCount >= RecurrencePolicy.MAX_ACTIVE_SERIES) {
            throw BusinessRuleException("Максимум ${RecurrencePolicy.MAX_ACTIVE_SERIES} активных периодических записей")
        }

        val (dayOfWeek, preferredTime) = RecurrencePolicy.extractLocalParts(startsAt, master.timezone)

        val firstDate = startsAt.atZone(ZoneId.of(master.timezone)).toLocalDate()
        val nextOccurrenceDate = RecurrencePolicy.advanceDate(firstDate, options.intervalWeeks)

        if (options.endsOn != null) {
            if (!options.endsOn.isAfter(nextOccurrenceDate)) {
                throw BusinessRuleException("Дата окончания должна быть после следующего повторения")
            }
        }

        val series = recurringBookingRepository.save(
            RecurringBooking(
                client = client,
                master = master,
                service = service,
                intervalWeeks = options.intervalWeeks,
                dayOfWeek = dayOfWeek,
                preferredTime = preferredTime,
                masterTimezone = master.timezone,
                endsOn = options.endsOn,
                nextOccurrenceDate = nextOccurrenceDate,
                lastGeneratedDate = firstDate,
            )
        )

        auditService.log(
            action = "RECURRING_BOOKING_CREATED",
            actorId = client.id,
            entityType = "RECURRING_BOOKING",
            entityId = series.id.toString(),
        )

        outboxService.publish(DomainEvent.RecurringSeriesCreated(series.id!!, series.toEventData()))

        return series
    }

    @Transactional(readOnly = true)
    fun getMySeries(user: User): List<RecurringBookingDto> =
        recurringBookingRepository.findAllByClientIdOrderByCreatedAtDesc(user.id!!)
            .map { RecurringBookingDto.from(it) }

    @Transactional
    fun cancelByClient(user: User, seriesId: UUID): RecurringBookingDto {
        val series = recurringBookingRepository.findById(seriesId)
            .orElseThrow { NotFoundException("Периодическая запись не найдена") }
        if (series.client.id != user.id) {
            throw AccessDeniedException("Нет доступа")
        }
        if (series.status != RecurringBookingStatus.ACTIVE) {
            throw BusinessRuleException("Серия уже отменена")
        }

        cancelSeries(series, SeriesCancelledBy.CLIENT, SeriesCancellationReason.CLIENT_REQUEST)

        auditService.log(
            action = "RECURRING_BOOKING_CANCELLED",
            actorId = user.id,
            entityType = "RECURRING_BOOKING",
            entityId = seriesId.toString(),
            reason = "CLIENT_REQUEST",
        )

        return RecurringBookingDto.from(series)
    }

    @Transactional
    fun cancelByMaster(masterUser: User, seriesId: UUID): RecurringBookingDto {
        val series = recurringBookingRepository.findById(seriesId)
            .orElseThrow { NotFoundException("Периодическая запись не найдена") }
        if (series.master.user.id != masterUser.id) {
            throw NotFoundException("Периодическая запись не найдена")
        }
        if (series.status != RecurringBookingStatus.ACTIVE) {
            throw BusinessRuleException("Серия уже отменена")
        }

        cancelSeries(series, SeriesCancelledBy.MASTER, SeriesCancellationReason.MASTER_REQUEST)

        outboxService.publish(DomainEvent.RecurringSeriesCancelled(series.id!!, series.toEventData()))

        auditService.log(
            action = "RECURRING_BOOKING_CANCELLED",
            actorId = masterUser.id,
            entityType = "RECURRING_BOOKING",
            entityId = seriesId.toString(),
            reason = "MASTER_REQUEST",
        )

        return RecurringBookingDto.from(series)
    }

    @Transactional
    fun processSeriesGeneration(series: RecurringBooking) {
        val horizon = LocalDate.now(clock).plusDays(RecurrencePolicy.GENERATION_HORIZON_DAYS)
        var iterations = 0
        while (series.nextOccurrenceDate <= horizon && iterations < RecurrencePolicy.MAX_CATCHUP_ITERATIONS) {
            val result = generateSingleOccurrence(series)
            iterations++
            if (result == GenerationResult.CREATED || result == GenerationResult.SERIES_CANCELLED) break
            // SKIPPED → continue loop to try next occurrence
        }
    }

    fun generateSingleOccurrence(series: RecurringBooking): GenerationResult {
        // Precondition: master inactive
        if (!series.master.isActive || series.master.user.status != UserStatus.ACTIVE) {
            cancelSeries(series, SeriesCancelledBy.SYSTEM, SeriesCancellationReason.MASTER_INACTIVE)
            outboxService.publish(DomainEvent.RecurringSeriesCancelled(series.id!!, series.toEventData()))
            return GenerationResult.SERIES_CANCELLED
        }

        // Precondition: service inactive
        if (!series.service.isActive) {
            cancelSeries(series, SeriesCancelledBy.SYSTEM, SeriesCancellationReason.SERVICE_INACTIVE)
            outboxService.publish(DomainEvent.RecurringSeriesCancelled(series.id!!, series.toEventData()))
            return GenerationResult.SERIES_CANCELLED
        }

        // Precondition: no-show block
        val noShowSince = Instant.now(clock).minusSeconds(NO_SHOW_BLOCK_WINDOW_DAYS * 86400)
        val noShowCount = bookingRepository.countNoShowsByClientSince(series.client.id!!, noShowSince)
        if (noShowCount >= MAX_NO_SHOWS) {
            cancelSeries(series, SeriesCancelledBy.SYSTEM, SeriesCancellationReason.NO_SHOW_POLICY)
            outboxService.publish(DomainEvent.RecurringSeriesCancelled(series.id!!, series.toEventData()))
            return GenerationResult.SERIES_CANCELLED
        }

        // Precondition: «чёрный список» (F2) — the master blocked this client → stop the series.
        // Mirrors the no-show-policy branch above (SYSTEM cancel); CLIENT_BLOCKED is suppressed
        // so the client is not notified (would reveal the block).
        if (clientBlockRepository?.existsByMasterIdAndClientId(series.master.id!!, series.client.id!!) == true) {
            cancelSeries(series, SeriesCancelledBy.SYSTEM, SeriesCancellationReason.CLIENT_BLOCKED)
            outboxService.publish(DomainEvent.RecurringSeriesCancelled(series.id!!, series.toEventData()))
            return GenerationResult.SERIES_CANCELLED
        }

        // Zombie check
        if (RecurrencePolicy.isUngeneratable(series.consecutiveSkips)) {
            cancelSeries(series, SeriesCancelledBy.SYSTEM, SeriesCancellationReason.UNGENERATABLE)
            outboxService.publish(DomainEvent.RecurringSeriesCancelled(series.id!!, series.toEventData()))
            return GenerationResult.SERIES_CANCELLED
        }

        val date = series.nextOccurrenceDate
        val availability = resolveDayAvailabilityForMaster(series.master, date)

        if (!availability.available) {
            return skipAndAdvance(series)
        }

        val startsAt = RecurrencePolicy.toInstant(date, series.preferredTime, series.masterTimezone)
        val endsAt = startsAt.plusSeconds(series.service.durationMinutes * 60L)

        // Validate within schedule windows by comparing INSTANTS anchored to the
        // occurrence date — not wall-clock LocalTime. A long service that pushes the
        // end past midnight wraps LocalTime.plusMinutes() to an early-morning value
        // that would wrongly pass `!slotEndTime.isAfter(w.end)` (same class of bug
        // fixed in SlotAvailabilityService.validateWithinSchedule).
        val zone = ZoneId.of(series.masterTimezone)
        val withinWindow = availability.windows.any { w ->
            val windowStart = date.atTime(w.start).atZone(zone).toInstant()
            val windowEnd = date.atTime(w.end).atZone(zone).toInstant()
            !startsAt.isBefore(windowStart) && !endsAt.isAfter(windowEnd)
        }
        if (!withinWindow) {
            return skipAndAdvance(series)
        }

        // Check no overlap with existing bookings (reuses `zone` from the window check above)
        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd = date.plusDays(1).atStartOfDay(zone).toInstant()
        val existing = bookingRepository.findPersonalNonCancelledForMasterOnDay(
            series.master.id!!, dayStart, dayEnd, BookingStatus.CANCELLED,
        )
        val bufferSeconds = series.master.bufferMinutes * 60L
        val overlaps = existing.any { b ->
            b.startsAt < endsAt && b.endsAt.plusSeconds(bufferSeconds) > startsAt
        }
        if (overlaps) {
            return skipAndAdvance(series)
        }

        // Check no overlap with time blocks
        if (timeBlockRepository.existsOverlapping(series.master.id!!, startsAt, endsAt)) {
            return skipAndAdvance(series)
        }

        // Idempotency check
        if (bookingRepository.existsByRecurringBookingIdAndStartsAt(series.id!!, startsAt)) {
            series.lastGeneratedDate = date
            advanceSeries(series)
            recurringBookingRepository.save(series)
            return GenerationResult.SKIPPED
        }

        // Create booking (wrap in try-catch for GIST constraint violations — concurrent overlap).
        // Recurring bookings follow the per-service autoConfirm flag (same rule as ad-hoc bookings).
        val autoConfirm = series.service.autoConfirm

        // Build the occurrence + its (cascade=ALL) service line, then persist via a
        // REQUIRES_NEW writer that saveAndFlush-es so the GIST exclusion fires + is
        // caught there without poisoning this series-advancement transaction. Null = a
        // concurrent overlap won the race → skip & advance (next tick retries the date).
        val newBooking = Booking(
            client = series.client,
            master = series.master,
            service = series.service,
            startsAt = startsAt,
            endsAt = endsAt,
            status = if (autoConfirm) BookingStatus.CONFIRMED else BookingStatus.PENDING,
            source = com.qleex.bookings.enums.BookingSource.RECURRING,
            paymentMode = PaymentMode.DEPOSIT_PLUS_CASH,
            servicePriceSnapshotKopecks = series.service.priceKopecks,
            depositPercentSnapshot = paymentFlowProperties.depositPercent,
            recurringBooking = series,
        )
        newBooking.serviceItems.add(
            BookingServiceItem(
                booking = newBooking, service = series.service,
                serviceName = series.service.name,
                priceKopecks = series.service.priceKopecks,
                durationMinutes = series.service.durationMinutes,
                sortOrder = 0,
            )
        )
        val booking = occurrenceWriter.trySaveOccurrence(newBooking) ?: run {
            log.warn("Recurring booking GIST overlap for series {} on {} — skipping", series.id, date)
            return skipAndAdvance(series)
        }

        outboxService.publish(
            DomainEvent.BookingCreated(booking.id!!, booking.toNotificationData())
        )

        series.consecutiveSkips = 0
        series.lastGeneratedDate = date
        advanceSeries(series)

        // Natural expiry check
        if (RecurrencePolicy.isExpired(series.nextOccurrenceDate, series.endsOn)) {
            cancelSeries(series, SeriesCancelledBy.SYSTEM, SeriesCancellationReason.NATURAL_EXPIRY)
        }

        recurringBookingRepository.save(series)
        return GenerationResult.CREATED
    }

    @Transactional
    fun cancelSeriesForMaster(masterId: UUID) {
        val activeSeries = recurringBookingRepository.findActiveByMasterId(masterId)
        for (series in activeSeries) {
            cancelSeries(series, SeriesCancelledBy.SYSTEM, SeriesCancellationReason.MASTER_INACTIVE)
            outboxService.publish(DomainEvent.RecurringSeriesCancelled(series.id!!, series.toEventData()))
            recurringBookingRepository.save(series)
        }
    }

    @Transactional
    fun cancelSeriesForService(serviceId: UUID) {
        val activeSeries = recurringBookingRepository.findActiveByServiceId(serviceId)
        for (series in activeSeries) {
            cancelSeries(series, SeriesCancelledBy.SYSTEM, SeriesCancellationReason.SERVICE_INACTIVE)
            outboxService.publish(DomainEvent.RecurringSeriesCancelled(series.id!!, series.toEventData()))
            recurringBookingRepository.save(series)
        }
    }

    // Writes series state + saves; make the transaction requirement explicit so it
    // can't silently split commits if ever called from a non-transactional context.
    // All current callers are @Transactional → REQUIRED inherits their tx.
    @Transactional
    fun cancelSeries(
        series: RecurringBooking,
        cancelledBy: SeriesCancelledBy,
        reason: SeriesCancellationReason,
    ) {
        series.status = RecurringBookingStatus.CANCELLED
        series.cancelledBy = cancelledBy
        series.cancellationReason = reason
        series.cancelledAt = Instant.now(clock)
        series.updatedAt = Instant.now(clock)
        recurringBookingRepository.save(series)
    }

    private fun skipAndAdvance(series: RecurringBooking): GenerationResult {
        series.consecutiveSkips++
        advanceSeries(series)
        recurringBookingRepository.save(series)
        return GenerationResult.SKIPPED
    }

    private fun advanceSeries(series: RecurringBooking) {
        series.nextOccurrenceDate = RecurrencePolicy.advanceDate(series.nextOccurrenceDate, series.intervalWeeks)
        series.updatedAt = Instant.now(clock)
    }

    private fun resolveDayAvailabilityForMaster(master: MasterProfile, date: LocalDate): DayAvailability {
        val customDayOfWeek = DayOfWeek.valueOf(date.dayOfWeek.name)
        val weeklySchedules = masterScheduleRepository.findAllByMasterIdAndDayOfWeek(master.id!!, customDayOfWeek)
        val exception = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(master.id!!, date)
        return resolveDayAvailability(master, date, weeklySchedules, exception)
    }

    private fun RecurringBooking.toEventData() = RecurringSeriesEventData(
        seriesId = id!!,
        clientId = client.id!!,
        masterId = master.id!!,
        masterChatId = master.user.telegramMasterChatId,
        clientChatId = client.telegramClientChatId,
        masterDisplayName = master.displayName,
        serviceName = service.name,
        intervalWeeks = intervalWeeks,
        dayOfWeek = dayOfWeek.name,
        preferredTime = preferredTime.toString(),
        cancellationReason = cancellationReason,
        cancelledBy = cancelledBy,
    )

    enum class GenerationResult { CREATED, SKIPPED, SERIES_CANCELLED }
}
