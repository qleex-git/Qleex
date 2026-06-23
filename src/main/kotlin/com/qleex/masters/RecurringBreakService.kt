package com.qleex.masters

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.CreateRecurringBreakDto
import com.qleex.masters.dto.RecurringBreakDto
import com.qleex.masters.entity.MasterRecurringBreak
import com.qleex.masters.repository.MasterRecurringBreakRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * T1.5 — recurring weekly breaks CRUD for the master. The slot-engine slice expansion lives in
 * [RecurringBreakExpander] (read path); this service owns create/list/delete (write path). Reachable
 * only via [RecurringBreakController], which is @ConditionalOnProperty-gated, so it runs only when the
 * feature is enabled.
 */
@Service
class RecurringBreakService(
    private val repository: MasterRecurringBreakRepository,
    private val masterProfileService: MasterProfileService,
) {
    companion object {
        const val MAX_RULES_PER_MASTER = 50
    }

    @Transactional
    fun create(user: User, dto: CreateRecurringBreakDto): List<RecurringBreakDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        if (dto.daysOfWeek.isEmpty()) throw BusinessRuleException("Выберите хотя бы один день")
        if (!dto.endTime.isAfter(dto.startTime)) {
            throw BusinessRuleException("Время окончания должно быть после начала")
        }
        val note = dto.note?.trim()?.ifBlank { null }

        val existing = repository.findAllByMasterId(profile.id!!)
        val existingKeys = existing.map { Triple(it.dayOfWeek, it.startTime, it.endTime) }.toSet()
        // Idempotent: a day that already has this exact window is left as-is (not a duplicate error).
        val toCreate = dto.daysOfWeek
            .filter { Triple(it, dto.startTime, dto.endTime) !in existingKeys }
            .map {
                MasterRecurringBreak(
                    master = profile,
                    dayOfWeek = it,
                    startTime = dto.startTime,
                    endTime = dto.endTime,
                    note = note,
                )
            }

        if (existing.size + toCreate.size > MAX_RULES_PER_MASTER) {
            throw BusinessRuleException("Достигнут лимит повторяющихся перерывов ($MAX_RULES_PER_MASTER)")
        }

        val saved = repository.saveAll(toCreate)
        // Return every row matching the requested window (newly saved + any pre-existing for those days).
        val requested = existing.filter {
            it.dayOfWeek in dto.daysOfWeek && it.startTime == dto.startTime && it.endTime == dto.endTime
        } + saved
        return requested.sortedWith(compareBy({ it.dayOfWeek }, { it.startTime })).map { RecurringBreakDto.from(it) }
    }

    fun list(user: User): List<RecurringBreakDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        return repository.findAllByMasterId(profile.id!!)
            .sortedWith(compareBy({ it.dayOfWeek }, { it.startTime }))
            .map { RecurringBreakDto.from(it) }
    }

    @Transactional
    fun delete(user: User, id: UUID) {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val rule = repository.findByIdAndMasterId(id, profile.id!!)
            ?: throw NotFoundException("Recurring break not found")
        repository.delete(rule)
    }
}
