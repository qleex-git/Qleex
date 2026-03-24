package com.qleex.masters

import com.qleex.bookings.SystemCancelReasons
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.recurring.RecurringBookingService
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.CreateScheduleExceptionDto
import com.qleex.masters.dto.MasterScheduleDto
import com.qleex.masters.dto.ScheduleExceptionDto
import com.qleex.masters.dto.SetVacationDto
import com.qleex.masters.dto.SetVacationResultDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterScheduleException
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.users.entity.User
import org.springframework.cache.annotation.CacheEvict
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Service
class MasterScheduleCommandService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
    private val bookingRepository: BookingRepository,
    private val recurringBookingService: RecurringBookingService,
    private val recurringBookingRepository: com.qleex.bookings.recurring.repository.RecurringBookingRepository,
    private val systemCancellationService: com.qleex.bookings.SystemBookingCancellationService,
    private val masterProfileService: MasterProfileService,
    private val clock: Clock,
) {

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun replaceSchedule(user: User, dto: UpsertScheduleDto): List<MasterScheduleDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        dto.slots.forEach { slot ->
            if (!slot.endTime.isAfter(slot.startTime)) {
                throw BusinessRuleException("End time must be after start time for ${slot.dayOfWeek}")
            }
        }
        masterScheduleRepository.deleteAllByMasterId(profile.id!!)
        val saved = dto.slots.map { slot ->
            masterScheduleRepository.save(
                MasterSchedule(
                    master = profile,
                    dayOfWeek = slot.dayOfWeek,
                    startTime = slot.startTime,
                    endTime = slot.endTime,
                )
            )
        }

        // Cancel recurring series that conflict with new schedule
        val activeSeries = recurringBookingRepository.findActiveByMasterId(profile.id!!)
        for (series in activeSeries) {
            val matchingSlots = dto.slots.filter { it.dayOfWeek == series.dayOfWeek }
            val fitsInSchedule = matchingSlots.any { slot ->
                val seriesEndTime = series.preferredTime.plusMinutes(series.service.durationMinutes.toLong())
                !series.preferredTime.isBefore(slot.startTime) && !seriesEndTime.isAfter(slot.endTime)
            }
            if (!fitsInSchedule) {
                recurringBookingService.cancelSeries(
                    series,
                    com.qleex.bookings.recurring.enums.SeriesCancelledBy.SYSTEM,
                    SeriesCancellationReason.SCHEDULE_CHANGED,
                )
            }
        }

        masterProfileService.updateCompletenessFor(profile)
        return saved.map { MasterScheduleDto.from(it) }
    }

    // ── Schedule Exceptions ────────────────────────────────────────────────

    fun getScheduleExceptions(user: User): List<ScheduleExceptionDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        return masterScheduleExceptionRepository.findAllByMasterId(profile.id!!)
            .map { ScheduleExceptionDto.from(it) }
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun upsertScheduleException(user: User, dto: CreateScheduleExceptionDto): ScheduleExceptionDto {
        val profile = masterProfileService.getMasterProfileByUser(user)

        // Validate: no past dates
        val today = LocalDate.now(clock.withZone(ZoneId.of(profile.timezone)))
        if (dto.date.isBefore(today)) {
            throw BusinessRuleException("Cannot create exception for a past date")
        }

        // Validate: max 365 exceptions
        val count = masterScheduleExceptionRepository.countByMasterId(profile.id!!)
        val existing = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(profile.id!!, dto.date)
        if (existing == null && count >= 365) {
            throw BusinessRuleException("Maximum 365 schedule exceptions allowed")
        }

        // Validate CUSTOM_HOURS
        if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) {
            if (dto.startTime == null || dto.endTime == null) {
                throw BusinessRuleException("Start time and end time are required for custom hours")
            }
            if (!dto.endTime.isAfter(dto.startTime)) {
                throw BusinessRuleException("End time must be after start time")
            }
            if (java.time.Duration.between(dto.startTime, dto.endTime).toMinutes() < 30) {
                throw BusinessRuleException("Custom hours window must be at least 30 minutes")
            }
        }

        // Validate note length
        if (dto.note != null && dto.note.length > 200) {
            throw BusinessRuleException("Note must not exceed 200 characters")
        }

        // Upsert: delete existing if present, then insert
        if (existing != null) {
            masterScheduleExceptionRepository.delete(existing)
        }

        val exception = masterScheduleExceptionRepository.save(
            MasterScheduleException(
                master = profile,
                exceptionDate = dto.date,
                type = dto.type,
                startTime = if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) dto.startTime else null,
                endTime = if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) dto.endTime else null,
                note = dto.note?.trim()?.takeIf { it.isNotBlank() },
            )
        )
        return ScheduleExceptionDto.from(exception)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun deleteScheduleException(user: User, exceptionId: UUID) {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val deleted = masterScheduleExceptionRepository.deleteByMasterIdAndId(profile.id!!, exceptionId)
        if (deleted == 0L) throw NotFoundException("Schedule exception not found")
    }

    // ── Vacation ────────────────────────────────────────────────────────────

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun setVacation(user: User, dto: SetVacationDto): SetVacationResultDto {
        val profile = masterProfileService.getMasterProfileByUser(user)

        // Clear vacation
        if (dto.vacationStart == null && dto.vacationEnd == null) {
            profile.vacationStart = null
            profile.vacationEnd = null
            profile.updatedAt = Instant.now()
            masterProfileRepository.save(profile)
            return SetVacationResultDto(profile = masterProfileService.buildProfileDto(profile), affectedBookingsCount = 0)
        }

        if (dto.vacationStart == null || dto.vacationEnd == null) {
            throw BusinessRuleException("Both vacationStart and vacationEnd must be provided, or both null to clear")
        }
        if (dto.vacationEnd.isBefore(dto.vacationStart)) {
            throw BusinessRuleException("Vacation end must not be before start")
        }

        profile.vacationStart = dto.vacationStart
        profile.vacationEnd = dto.vacationEnd
        profile.updatedAt = Instant.now()
        masterProfileRepository.save(profile)

        // Auto-cancel affected bookings in vacation range
        val zone = try { ZoneId.of(profile.timezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val rangeStart = dto.vacationStart.atStartOfDay(zone).toInstant()
        val rangeEnd = dto.vacationEnd.plusDays(1).atStartOfDay(zone).toInstant()
        val affected = bookingRepository.findFutureInRange(
            profile.id!!, listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED), rangeStart, rangeEnd
        )
        val cancelledIds = systemCancellationService.cancelBookings(affected, SystemCancelReasons.VACATION)

        return SetVacationResultDto(
            profile = masterProfileService.buildProfileDto(profile),
            affectedBookingsCount = affected.size,
            cancelledBookingIds = cancelledIds,
        )
    }
}
