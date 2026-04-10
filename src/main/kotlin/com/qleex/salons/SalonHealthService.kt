package com.qleex.salons

import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.dto.HealthLevel
import com.qleex.salons.dto.SalonHealthDto
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.teamchat.TeamChatMessageRepository
import com.qleex.salons.teamchat.TeamChatThreadRepository
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class SalonHealthService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val bookingRepository: BookingRepository,
    private val threadRepository: TeamChatThreadRepository,
    private val messageRepository: TeamChatMessageRepository,
    private val clock: Clock,
) {

    fun computeHealth(salonId: UUID): SalonHealthDto {
        val salon = salonRepository.findById(salonId)
            .orElseThrow { NotFoundException("Салон не найден") }

        val now = Instant.now(clock)
        val thirtyDaysAgo = now.minus(30, ChronoUnit.DAYS)

        val signals = mutableListOf<String>()
        var score = 100

        // 1. Active masters check
        val masters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)
        if (masters.isEmpty()) {
            score -= 30
            signals.add("Нет активных мастеров")
        }

        // 2. Recent booking activity (last 30 days)
        val recentBookings = bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(
            masters.map { it.id!! },
            thirtyDaysAgo,
        )
        if (recentBookings == 0L) {
            score -= 25
            signals.add("Нет записей за 30 дней")
        }

        // 3. Cancellation pressure (cancelled by master / total)
        if (recentBookings > 5) {
            val cancelledByMaster = bookingRepository.countCancelledBySalonMasterIdsAndCancelledByAfter(
                masters.map { it.id!! },
                com.qleex.bookings.enums.CancelledBy.MASTER,
                thirtyDaysAgo,
            )
            val cancellationRate = cancelledByMaster.toDouble() / recentBookings
            if (cancellationRate > 0.3) {
                score -= 20
                signals.add("Высокий процент отмен (${(cancellationRate * 100).toInt()}%)")
            } else if (cancellationRate > 0.15) {
                score -= 10
                signals.add("Повышенный процент отмен (${(cancellationRate * 100).toInt()}%)")
            }
        }

        // 4. Team chat activity (silent team = disengaged)
        val thread = threadRepository.findBySalonId(salonId)
        if (thread != null) {
            val recentMessages = messageRepository.countByThreadIdAfter(thread.id!!, thirtyDaysAgo)
            if (recentMessages == 0L && masters.size > 1) {
                score -= 10
                signals.add("Нет активности в чате команды за 30 дней")
            }
        }

        // 5. All masters on vacation
        val allOnVacation = masters.isNotEmpty() && masters.all { m ->
            val vStart = m.vacationStart
            val vEnd = m.vacationEnd
            vStart != null && vEnd != null &&
                !java.time.LocalDate.ofInstant(now, java.time.ZoneOffset.UTC).isBefore(vStart) &&
                !java.time.LocalDate.ofInstant(now, java.time.ZoneOffset.UTC).isAfter(vEnd)
        }
        if (allOnVacation) {
            score -= 15
            signals.add("Все мастера в отпуске")
        }

        // 6. Salon inactive
        if (!salon.isActive) {
            score -= 40
            signals.add("Салон деактивирован")
        }

        val clampedScore = score.coerceIn(0, 100)
        val level = when {
            clampedScore >= 70 -> HealthLevel.HEALTHY
            clampedScore >= 40 -> HealthLevel.WARNING
            else -> HealthLevel.CRITICAL
        }

        if (signals.isEmpty()) signals.add("Всё в порядке")

        return SalonHealthDto(
            salonId = salonId,
            score = clampedScore,
            level = level,
            signals = signals,
        )
    }
}
