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
import com.qleex.masters.enums.DayOfWeek as QDayOfWeek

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
    private val log = org.slf4j.LoggerFactory.getLogger(javaClass)

    private companion object {
        const val AUTO_CANCEL_PAGE_SIZE = 1000
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun replaceSchedule(user: User, dto: UpsertScheduleDto): List<MasterScheduleDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        // Whole-week shape gate (per-window direction + no intra-day overlap). Runs BEFORE
        // the delete-then-insert below, so a rejected payload leaves the stored week intact.
        WeeklyScheduleValidator.validate(
            dto.slots.map { WeeklyScheduleValidator.Window(it.dayOfWeek, it.startTime, it.endTime) },
        )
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

        // Cancel PENDING/CONFIRMED bookings that no longer fit within the new schedule
        cancelBookingsOutsideNewSchedule(profile, dto, saved)

        masterProfileService.updateCompletenessFor(profile)
        return saved.map { MasterScheduleDto.from(it) }
    }

    private fun cancelBookingsOutsideNewSchedule(
        profile: com.qleex.masters.entity.MasterProfile,
        dto: UpsertScheduleDto,
        savedSchedules: List<MasterSchedule>,
    ) {
        val zone = try { ZoneId.of(profile.timezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val now = Instant.now(clock)
        val rangeEnd = now.plus(java.time.Duration.ofDays(profile.maxAdvanceDays.toLong()))
        // M14 — cap at 1000 future bookings. maxAdvanceDays is typically
        // 30-90; even at 30 mins/slot × 12 hrs/day × 90 days = 2160 max
        // slots, but realistic dense schedules max ~3-5 bookings/day = 450.
        // 1000 generous headroom.
        //
        // V86 — PERSONAL scope. `dto` is this profile's OWN weekly schedule; a salon
        // employee has her own `SalonMasterSchedule` (SalonMasterScheduleService), so
        // the owner narrowing his own hours must not cancel her clients' bookings.
        val activeBookings = bookingRepository.findPersonalFutureInRange(
            profile.id!!, listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED), now, rangeEnd,
            org.springframework.data.domain.PageRequest.of(0, AUTO_CANCEL_PAGE_SIZE),
        )
        if (activeBookings.size >= AUTO_CANCEL_PAGE_SIZE) {
            log.warn(
                "Schedule-change auto-cancel hit the {}-booking cap for master {} — bookings beyond the cap stay active; manual follow-up needed",
                AUTO_CANCEL_PAGE_SIZE, profile.id,
            )
        }
        if (activeBookings.isEmpty()) return

        val newScheduleByDow = dto.slots.groupBy { it.dayOfWeek }

        val outsideSchedule = activeBookings.filter { booking ->
            val bookingDate = booking.startsAt.atZone(zone).toLocalDate()
            val dow = QDayOfWeek.valueOf(bookingDate.dayOfWeek.name)
            val slots = newScheduleByDow[dow]
            if (slots.isNullOrEmpty()) return@filter true
            val startTime = booking.startsAt.atZone(zone).toLocalTime()
            val endTime = booking.endsAt.atZone(zone).toLocalTime()
            slots.none { slot -> !startTime.isBefore(slot.startTime) && !endTime.isAfter(slot.endTime) }
        }

        if (outsideSchedule.isNotEmpty()) {
            systemCancellationService.cancelBookings(outsideSchedule, SystemCancelReasons.SCHEDULE_CHANGED)
        }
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
            throw BusinessRuleException("Нельзя создать исключение на прошедшую дату")
        }

        // Validate: max 365 exceptions
        val count = masterScheduleExceptionRepository.countByMasterId(profile.id!!)
        val existing = masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(profile.id!!, dto.date)
        if (existing == null && count >= 365) {
            throw BusinessRuleException("Максимум 365 исключений в расписании")
        }

        // Validate CUSTOM_HOURS
        if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) {
            if (dto.startTime == null || dto.endTime == null) {
                throw BusinessRuleException("Укажите время начала и окончания для особых часов")
            }
            if (!dto.endTime.isAfter(dto.startTime)) {
                throw BusinessRuleException("Время окончания должно быть позже начала")
            }
            if (java.time.Duration.between(dto.startTime, dto.endTime).toMinutes() < 30) {
                throw BusinessRuleException("Минимальное окно особых часов — 30 минут")
            }
        }

        // Validate note length
        if (dto.note != null && dto.note.length > 200) {
            throw BusinessRuleException("Заметка не должна превышать 200 символов")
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
        if (deleted == 0L) throw NotFoundException("Исключение расписания не найдено")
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
            profile.updatedAt = Instant.now(clock)
            masterProfileRepository.save(profile)
            return SetVacationResultDto(profile = masterProfileService.buildProfileDto(profile), affectedBookingsCount = 0)
        }

        if (dto.vacationStart == null || dto.vacationEnd == null) {
            throw BusinessRuleException("Укажите обе даты отпуска или оставьте обе пустыми для сброса")
        }
        if (dto.vacationEnd.isBefore(dto.vacationStart)) {
            throw BusinessRuleException("Дата окончания отпуска не может быть раньше начала")
        }

        profile.vacationStart = dto.vacationStart
        profile.vacationEnd = dto.vacationEnd
        profile.updatedAt = Instant.now(clock)
        masterProfileRepository.save(profile)

        // Auto-cancel affected bookings in vacation range
        val zone = try { ZoneId.of(profile.timezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val rangeStart = dto.vacationStart.atStartOfDay(zone).toInstant()
        val rangeEnd = dto.vacationEnd.plusDays(1).atStartOfDay(zone).toInstant()
        // M14 — cap at 1000 (see schedule-edit path above for sizing).
        //
        // V86 — PERSONAL scope. `profile.vacationStart/End` is THIS person's vacation;
        // a salon employee has her own vacation fields and her own auto-cancel path
        // (SalonMasterScheduleService.setVacation), so the owner going away does not
        // cancel her bookings. `affectedBookingsCount` below stays truthful — it is
        // `affected.size`, i.e. exactly the set handed to cancelBookings, so the number
        // and the cancellations move together and neither over-promises.
        val affected = bookingRepository.findPersonalFutureInRange(
            profile.id!!, listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED), rangeStart, rangeEnd,
            org.springframework.data.domain.PageRequest.of(0, AUTO_CANCEL_PAGE_SIZE),
        )
        if (affected.size >= AUTO_CANCEL_PAGE_SIZE) {
            log.warn(
                "Vacation auto-cancel hit the {}-booking cap for master {} — bookings beyond the cap stay active during vacation; manual follow-up needed",
                AUTO_CANCEL_PAGE_SIZE, profile.id,
            )
        }
        val cancelledIds = systemCancellationService.cancelBookings(affected, SystemCancelReasons.VACATION)

        return SetVacationResultDto(
            profile = masterProfileService.buildProfileDto(profile),
            affectedBookingsCount = affected.size,
            cancelledBookingIds = cancelledIds,
        )
    }
}
