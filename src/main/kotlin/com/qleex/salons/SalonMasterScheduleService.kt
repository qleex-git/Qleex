package com.qleex.salons

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.SlotType
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.validation.ALLOWED_SLOT_STEP_MINUTES
import com.qleex.masters.dto.CreateScheduleExceptionDto
import com.qleex.masters.dto.CreateTimeBlockDto
import com.qleex.masters.dto.ScheduleExceptionDto
import com.qleex.masters.dto.SetVacationDto
import com.qleex.masters.dto.TimeBlockDto
import com.qleex.masters.enums.ScheduleExceptionType
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.dto.SalonMasterDto
import com.qleex.salons.dto.SetSalonMasterVacationResultDto
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.entity.SalonMasterScheduleException
import com.qleex.salons.entity.SalonMasterTimeBlock
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleExceptionRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonMasterTimeBlockRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Service
class SalonMasterScheduleService(
    private val salonMasterRepository: SalonMasterRepository,
    private val exceptionRepository: SalonMasterScheduleExceptionRepository,
    private val timeBlockRepository: SalonMasterTimeBlockRepository,
    private val scheduleRepository: SalonMasterScheduleRepository,
    private val serviceRepository: SalonMasterServiceRepository,
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val clock: Clock,
) {

    // ── Schedule Exceptions ────────────────────────────────────────────────

    fun getScheduleExceptions(user: User, smId: UUID): List<ScheduleExceptionDto> {
        val sm = loadOwnedSalonMaster(user, smId)
        return exceptionRepository.findAllBySalonMasterId(sm.id!!)
            .map { ScheduleExceptionDto.from(it) }
    }

    @Transactional
    fun upsertScheduleException(user: User, smId: UUID, dto: CreateScheduleExceptionDto): ScheduleExceptionDto {
        val sm = loadOwnedSalonMaster(user, smId)

        val today = LocalDate.now(clock.withZone(resolveOwnerZone(sm)))
        if (dto.date.isBefore(today)) {
            throw BusinessRuleException("Нельзя создать исключение на прошедшую дату")
        }

        val count = exceptionRepository.countBySalonMasterId(sm.id!!)
        val existing = exceptionRepository.findBySalonMasterIdAndExceptionDate(sm.id!!, dto.date)
        if (existing == null && count >= 365) {
            throw BusinessRuleException("Максимум 365 исключений в расписании")
        }

        if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) {
            if (dto.startTime == null || dto.endTime == null) {
                throw BusinessRuleException("Укажите время начала и окончания для особых часов")
            }
            if (!dto.endTime.isAfter(dto.startTime)) {
                throw BusinessRuleException("Время окончания должно быть позже начала")
            }
            if (Duration.between(dto.startTime, dto.endTime).toMinutes() < 30) {
                throw BusinessRuleException("Минимальное окно особых часов — 30 минут")
            }
        }

        if (dto.note != null && dto.note.length > 200) {
            throw BusinessRuleException("Заметка не должна превышать 200 символов")
        }

        if (existing != null) {
            exceptionRepository.delete(existing)
        }

        val exception = exceptionRepository.save(
            SalonMasterScheduleException(
                salonMaster = sm,
                exceptionDate = dto.date,
                type = dto.type,
                startTime = if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) dto.startTime else null,
                endTime = if (dto.type == ScheduleExceptionType.CUSTOM_HOURS) dto.endTime else null,
                note = dto.note?.trim()?.takeIf { it.isNotBlank() },
            ),
        )
        return ScheduleExceptionDto.from(exception)
    }

    @Transactional
    fun deleteScheduleException(user: User, smId: UUID, exceptionId: UUID) {
        val sm = loadOwnedSalonMaster(user, smId)
        val deleted = exceptionRepository.deleteBySalonMasterIdAndId(sm.id!!, exceptionId)
        if (deleted == 0L) throw NotFoundException("Исключение расписания не найдено")
    }

    // ── Vacation ────────────────────────────────────────────────────────────

    @Transactional
    fun setVacation(user: User, smId: UUID, dto: SetVacationDto): SetSalonMasterVacationResultDto {
        val sm = loadOwnedSalonMaster(user, smId)

        if (dto.vacationStart == null && dto.vacationEnd == null) {
            sm.vacationStart = null
            sm.vacationEnd = null
            sm.updatedAt = Instant.now(clock)
            salonMasterRepository.save(sm)
            return SetSalonMasterVacationResultDto(
                salonMaster = buildDto(sm),
                affectedBookingsCount = 0,
            )
        }

        if (dto.vacationStart == null || dto.vacationEnd == null) {
            throw BusinessRuleException("Укажите обе даты отпуска или оставьте обе пустыми для сброса")
        }
        if (dto.vacationEnd.isBefore(dto.vacationStart)) {
            throw BusinessRuleException("Дата окончания отпуска не может быть раньше начала")
        }

        sm.vacationStart = dto.vacationStart
        sm.vacationEnd = dto.vacationEnd
        sm.updatedAt = Instant.now(clock)
        salonMasterRepository.save(sm)

        val zone = resolveOwnerZone(sm)
        val rangeStart = dto.vacationStart.atStartOfDay(zone).toInstant()
        val rangeEnd = dto.vacationEnd.plusDays(1).atStartOfDay(zone).toInstant()
        val affected = bookingRepository.findBySalonMasterInRange(sm.id!!, rangeStart, rangeEnd)
            .count { it.status == BookingStatus.PENDING || it.status == BookingStatus.CONFIRMED }

        return SetSalonMasterVacationResultDto(
            salonMaster = buildDto(sm),
            affectedBookingsCount = affected,
        )
    }

    // ── Buffer ──────────────────────────────────────────────────────────────

    @Transactional
    fun setBuffer(user: User, smId: UUID, bufferMinutes: Int): SalonMasterDto {
        val sm = loadOwnedSalonMaster(user, smId)
        if (bufferMinutes < 0 || bufferMinutes > 120) {
            throw BusinessRuleException("Буфер должен быть от 0 до 120 минут")
        }
        sm.bufferMinutes = bufferMinutes
        sm.updatedAt = Instant.now(clock)
        salonMasterRepository.save(sm)
        return buildDto(sm)
    }

    // ── «Сетка записи»: шаг + тип слотов ────────────────────────────────────

    /**
     * Targeted update of ONE salon master's slot grid — «шаг записи» and, optionally,
     * «тип слотов». Mirrors [setBuffer]: touches only these two columns, never the
     * schedule/services/vacation of the master.
     *
     * The step is deliberately per salon master rather than inherited from the salon
     * owner's profile — see the KDoc on [com.qleex.salons.entity.SalonMaster.slotStepMinutes].
     *
     * `slotType == null` means "field omitted" → preserve, which is what keeps the
     * pre-type request body valid.
     */
    @Transactional
    fun setSlotStep(user: User, smId: UUID, slotStepMinutes: Int, slotType: SlotType? = null): SalonMasterDto {
        val sm = loadOwnedSalonMaster(user, smId)
        // Backstop for callers that bypass @ValidSlotStep on the DTO; the DB CHECK
        // salon_masters_slot_step_minutes_check (V84) is the last line of defence.
        if (slotStepMinutes !in ALLOWED_SLOT_STEP_MINUTES) {
            throw BusinessRuleException("Шаг записи должен быть одним из: 5, 10, 15, 20, 30, 60 минут")
        }
        sm.slotStepMinutes = slotStepMinutes
        if (slotType != null) sm.slotType = slotType
        sm.updatedAt = Instant.now(clock)
        salonMasterRepository.save(sm)
        return buildDto(sm)
    }

    /**
     * «Тип графика» салонного мастера (Feature 4, V91) — WEEKLY ↔ CYCLIC. Cross-field
     * валидация зеркалит DB CHECK `salon_masters_cyclic_shape_check` и
     * MasterProfileService.updateScheduleConfig; WEEKLY очищает ротацию.
     */
    @Transactional
    fun setScheduleConfig(user: User, smId: UUID, dto: com.qleex.masters.dto.SetScheduleConfigDto): SalonMasterDto {
        val sm = loadOwnedSalonMaster(user, smId)
        val type = dto.scheduleType ?: throw BusinessRuleException("Тип графика обязателен")
        if (type == com.qleex.masters.enums.ScheduleType.CYCLIC) {
            val workDays = dto.cycleWorkDays ?: throw BusinessRuleException("Укажите число рабочих дней")
            val offDays = dto.cycleOffDays ?: throw BusinessRuleException("Укажите число выходных дней")
            val anchor = dto.cycleAnchorDate ?: throw BusinessRuleException("Укажите дату начала цикла")
            val start = dto.cycleStartTime ?: throw BusinessRuleException("Укажите время начала работы")
            val end = dto.cycleEndTime ?: throw BusinessRuleException("Укажите время окончания работы")
            if (workDays < 1) throw BusinessRuleException("Рабочих дней в цикле должно быть не меньше одного")
            if (offDays < 0) throw BusinessRuleException("Число выходных не может быть отрицательным")
            if (workDays + offDays < 1) throw BusinessRuleException("Длина цикла должна быть не меньше одного дня")
            if (!start.isBefore(end)) throw BusinessRuleException("Время начала должно быть раньше времени окончания")
            val from = dto.scheduleEffectiveFrom
            val to = dto.scheduleEffectiveTo
            if (from != null && to != null && to.isBefore(from)) {
                throw BusinessRuleException("Дата окончания периода раньше даты начала")
            }
            sm.scheduleType = com.qleex.masters.enums.ScheduleType.CYCLIC
            sm.cycleWorkDays = workDays
            sm.cycleOffDays = offDays
            sm.cycleAnchorDate = anchor
            sm.cycleStartTime = start
            sm.cycleEndTime = end
            sm.scheduleEffectiveFrom = from
            sm.scheduleEffectiveTo = to
        } else {
            sm.scheduleType = com.qleex.masters.enums.ScheduleType.WEEKLY
            sm.cycleWorkDays = null
            sm.cycleOffDays = null
            sm.cycleAnchorDate = null
            sm.cycleStartTime = null
            sm.cycleEndTime = null
            sm.scheduleEffectiveFrom = null
            sm.scheduleEffectiveTo = null
        }
        sm.updatedAt = Instant.now(clock)
        salonMasterRepository.save(sm)
        return buildDto(sm)
    }

    // ── Time Blocks ─────────────────────────────────────────────────────────

    fun getTimeBlocks(user: User, smId: UUID, from: Instant, to: Instant): List<TimeBlockDto> {
        val sm = loadOwnedSalonMaster(user, smId)
        return timeBlockRepository.findOverlappingRange(sm.id!!, from, to)
            .map { TimeBlockDto.from(it) }
    }

    @Transactional
    fun createTimeBlock(user: User, smId: UUID, dto: CreateTimeBlockDto): TimeBlockDto {
        val sm = loadOwnedSalonMaster(user, smId)

        if (dto.startsAt.isBefore(Instant.now(clock))) {
            throw BusinessRuleException("Нельзя создать блок в прошлом")
        }
        if (!dto.endsAt.isAfter(dto.startsAt)) {
            throw BusinessRuleException("Время окончания должно быть позже начала")
        }
        if (Duration.between(dto.startsAt, dto.endsAt).toHours() > 24) {
            throw BusinessRuleException("Максимальная длительность блока — 24 часа")
        }
        if (timeBlockRepository.existsOverlapping(sm.id!!, dto.startsAt, dto.endsAt)) {
            throw BusinessRuleException("Блок пересекается с существующим")
        }

        val block = timeBlockRepository.save(
            SalonMasterTimeBlock(
                salonMaster = sm,
                startsAt = dto.startsAt,
                endsAt = dto.endsAt,
                reason = dto.reason?.trim()?.takeIf { it.isNotBlank() },
            ),
        )
        return TimeBlockDto.from(block)
    }

    @Transactional
    fun deleteTimeBlock(user: User, smId: UUID, blockId: UUID) {
        val sm = loadOwnedSalonMaster(user, smId)
        val block = timeBlockRepository.findByIdAndSalonMasterId(blockId, sm.id!!)
            ?: throw NotFoundException("Блок времени не найден")
        timeBlockRepository.delete(block)
    }

    // ── Private helpers ─────────────────────────────────────────────────────

    private fun loadOwnedSalonMaster(user: User, smId: UUID): SalonMaster {
        val sm = salonMasterRepository.findById(smId)
            .orElseThrow { NotFoundException("Мастер салона не найден") }
        if (sm.salon.owner.id != user.id) throw NotFoundException("Мастер салона не найден")
        return sm
    }

    private fun resolveOwnerZone(sm: SalonMaster): ZoneId {
        val ownerProfile = masterProfileRepository.findByUserId(sm.salon.owner.id!!)
        val tz = ownerProfile?.timezone ?: "UTC"
        return try { ZoneId.of(tz) } catch (_: Exception) { ZoneId.of("UTC") }
    }

    private fun buildDto(sm: SalonMaster): SalonMasterDto {
        val schedules = scheduleRepository.findAllBySalonMasterId(sm.id!!)
        val services = serviceRepository.findAllBySalonMasterIdAndIsActiveTrue(sm.id!!)
        val today = LocalDate.now(clock.withZone(resolveOwnerZone(sm)))
        return SalonMasterDto.from(sm, schedules, services, today)
    }
}
