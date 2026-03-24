package com.qleex.masters

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.DayAvailabilityDto
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

@Service
@Transactional(readOnly = true)
class MasterAvailabilityQueryService(
    private val masterProfileRepository: MasterProfileRepository,
    private val masterScheduleRepository: MasterScheduleRepository,
    private val masterScheduleExceptionRepository: MasterScheduleExceptionRepository,
) {

    fun getPublicAvailability(masterId: UUID, from: LocalDate, to: LocalDate): List<DayAvailabilityDto> {
        val master = masterProfileRepository.findById(masterId)
            .orElseThrow { NotFoundException("Master not found") }

        val maxDays = 90L
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) > maxDays) {
            throw BusinessRuleException("Maximum range is $maxDays days")
        }

        val schedules = masterScheduleRepository.findAllByMasterId(master.id!!)
        val exceptions = masterScheduleExceptionRepository
            .findAllByMasterIdAndExceptionDateBetween(master.id!!, from, to)
            .associateBy { it.exceptionDate }

        val result = mutableListOf<DayAvailabilityDto>()
        var date = from
        while (!date.isAfter(to)) {
            val dayOfWeek = com.qleex.masters.enums.DayOfWeek.valueOf(date.dayOfWeek.name)
            val dailySchedules = schedules.filter { it.dayOfWeek == dayOfWeek }
            val exception = exceptions[date]

            val availability = resolveDayAvailability(master, date, dailySchedules, exception)
            val status = if (availability.available) DayAvailabilityDto.DayStatus.OPEN else DayAvailabilityDto.DayStatus.CLOSED
            result.add(DayAvailabilityDto(date = date, status = status))
            date = date.plusDays(1)
        }
        return result
    }
}
