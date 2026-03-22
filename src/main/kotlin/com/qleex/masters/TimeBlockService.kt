package com.qleex.masters

import com.qleex.bookings.enums.BookingStatus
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
import java.time.ZoneId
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
        val MAX_DURATION: Duration = Duration.ofHours(24)
    }

    @Transactional
    fun create(user: User, dto: CreateTimeBlockDto): TimeBlockDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val zone = try { ZoneId.of(profile.timezone) } catch (_: Exception) { ZoneId.of("UTC") }
        val now = Instant.now(clock)

        // Must be in the future (master-local)
        if (!dto.startsAt.isAfter(now)) {
            throw BusinessRuleException("Время начала должно быть в будущем")
        }

        // End after start
        if (!dto.endsAt.isAfter(dto.startsAt)) {
            throw BusinessRuleException("Время окончания должно быть после начала")
        }

        // Max 24h duration
        if (Duration.between(dto.startsAt, dto.endsAt) > MAX_DURATION) {
            throw BusinessRuleException("Максимальная длительность блокировки — 24 часа")
        }

        // Same local day (v1 restriction)
        val startDate = dto.startsAt.atZone(zone).toLocalDate()
        val endDate = dto.endsAt.atZone(zone).toLocalDate()
        if (startDate != endDate) {
            throw BusinessRuleException("Блокировка должна быть в пределах одного дня")
        }

        // Check overlap with existing bookings
        val dayStart = startDate.atStartOfDay(zone).toInstant()
        val dayEnd = startDate.plusDays(1).atStartOfDay(zone).toInstant()
        val existingBookings = bookingRepository.findNonCancelledForMasterOnDay(
            profile.id!!, dayStart, dayEnd, BookingStatus.CANCELLED
        )
        val overlapWithBooking = existingBookings.any { b ->
            b.startsAt.isBefore(dto.endsAt) && b.endsAt.isAfter(dto.startsAt)
        }
        if (overlapWithBooking) {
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
