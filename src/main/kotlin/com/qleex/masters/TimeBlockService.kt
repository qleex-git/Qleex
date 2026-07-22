package com.qleex.masters

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.CreateTimeBlockDto
import com.qleex.masters.dto.TimeBlockDto
import com.qleex.masters.entity.MasterTimeBlock
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.users.entity.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class TimeBlockService(
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val masterProfileService: MasterProfileService,
    private val bookingRepository: BookingRepository,
    private val clock: Clock,
) {
    companion object {
        const val MAX_FUTURE_BLOCKS = 50
        const val MAX_LIST_RANGE_DAYS = 90L
        val MAX_DURATION: Duration = Duration.ofDays(30) // T1.5 — multi-day blocks (e.g. a vacation)
    }

    @Transactional
    fun create(user: User, dto: CreateTimeBlockDto): TimeBlockDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val now = Instant.now(clock)

        // Must be in the future (master-local)
        if (!dto.startsAt.isAfter(now)) {
            throw BusinessRuleException("Время начала должно быть в будущем")
        }

        // End after start
        if (!dto.endsAt.isAfter(dto.startsAt)) {
            throw BusinessRuleException("Время окончания должно быть после начала")
        }

        // T1.5 — multi-day blocks allowed (the single-day v1 restriction is lifted), capped at
        // MAX_DURATION. The gist EXCLUDE on master_time_blocks handles block-vs-block overlap.
        if (Duration.between(dto.startsAt, dto.endsAt) > MAX_DURATION) {
            throw BusinessRuleException("Максимальная длительность блокировки — 30 дней")
        }

        // Overlap with any non-cancelled booking across the FULL block range. The range query
        // already applies the interval-overlap predicate (startsAt < rangeEnd AND endsAt > rangeStart),
        // so a non-empty result IS an overlap — works for multi-day spans, not just one day.
        //
        // V86 — PERSONAL scope. A `MasterTimeBlock` blocks THIS master's own chair; the salon
        // analogue is `SalonMasterTimeBlock` (guarded by `no_sm_time_block_overlap`), which each
        // employee owns. An employee's booking must therefore not stop the owner from blocking
        // his own morning, and blocking it does not free or occupy her calendar.
        val overlappingBookings = bookingRepository.findPersonalNonCancelledForMastersInRange(
            listOf(profile.id!!), dto.startsAt, dto.endsAt,
        )
        if (overlappingBookings.isNotEmpty()) {
            throw BusinessRuleException("Выбранное время пересекается с существующей записью")
        }

        // Max future blocks limit
        if (timeBlockRepository.countFutureByMasterId(profile.id!!, now) >= MAX_FUTURE_BLOCKS) {
            throw BusinessRuleException("Достигнут лимит блокировок ($MAX_FUTURE_BLOCKS)")
        }

        val reason = dto.reason?.trim()?.ifBlank { null }

        return try {
            val block = timeBlockRepository.save(
                MasterTimeBlock(
                    master = profile,
                    startsAt = dto.startsAt,
                    endsAt = dto.endsAt,
                    reason = reason,
                )
            )
            TimeBlockDto.from(block)
        } catch (e: DataIntegrityViolationException) {
            throw BusinessRuleException("Время уже заблокировано")
        }
    }

    @Transactional
    fun delete(user: User, blockId: UUID) {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val block = timeBlockRepository.findByIdAndMasterId(blockId, profile.id!!)
            ?: throw NotFoundException("Time block not found")
        if (!block.startsAt.isAfter(Instant.now(clock))) {
            throw BusinessRuleException("Нельзя удалить прошедшую или текущую блокировку")
        }
        timeBlockRepository.delete(block)
    }

    fun list(user: User, from: Instant, to: Instant): List<TimeBlockDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val days = Duration.between(from, to).toDays()
        if (days > MAX_LIST_RANGE_DAYS || days < 0) {
            throw BusinessRuleException("Максимальный диапазон — $MAX_LIST_RANGE_DAYS дней")
        }
        return timeBlockRepository.findOverlappingRange(profile.id!!, from, to)
            .map { TimeBlockDto.from(it) }
    }
}
