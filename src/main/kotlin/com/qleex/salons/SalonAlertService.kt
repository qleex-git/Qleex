package com.qleex.salons

import com.qleex.bookings.repository.BookingRepository
import com.qleex.salons.dto.SalonAlertDto
import com.qleex.salons.dto.SalonAlertSeverity
import com.qleex.salons.dto.SalonAlertType
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class SalonAlertService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val bookingRepository: BookingRepository,
    private val clock: Clock,
) {

    fun getAlertsForSalon(salonId: UUID): List<SalonAlertDto> {
        val salon = salonRepository.findById(salonId).orElse(null) ?: return emptyList()
        val now = Instant.now(clock)
        val today = LocalDate.ofInstant(now, ZoneOffset.UTC)
        val thirtyDaysAgo = now.minus(30, ChronoUnit.DAYS)
        val alerts = mutableListOf<SalonAlertDto>()

        val masters = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)
        val masterIds = masters.map { it.id!! }

        // Salon inactive
        if (!salon.isActive) {
            alerts.add(
                SalonAlertDto(
                    type = SalonAlertType.SALON_INACTIVE,
                    severity = SalonAlertSeverity.CRITICAL,
                    message = "Салон деактивирован",
                    salonId = salonId,
                    detectedAt = now,
                ),
            )
        }

        // All masters on vacation
        if (masters.isNotEmpty()) {
            val allOnVacation = masters.all { m ->
                val vs = m.vacationStart
                val ve = m.vacationEnd
                vs != null && ve != null && !today.isBefore(vs) && !today.isAfter(ve)
            }
            if (allOnVacation) {
                alerts.add(
                    SalonAlertDto(
                        type = SalonAlertType.ALL_MASTERS_ON_VACATION,
                        severity = SalonAlertSeverity.WARNING,
                        message = "Все мастера в отпуске",
                        salonId = salonId,
                        detectedAt = now,
                    ),
                )
            }
        }

        // No bookings in 30 days
        if (masterIds.isNotEmpty()) {
            val recentCount = bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(masterIds, thirtyDaysAgo)
            if (recentCount == 0L) {
                alerts.add(
                    SalonAlertDto(
                        type = SalonAlertType.NO_BOOKINGS_30D,
                        severity = SalonAlertSeverity.WARNING,
                        message = "Нет записей за последние 30 дней",
                        salonId = salonId,
                        detectedAt = now,
                    ),
                )
            }

            // High cancellation rate
            if (recentCount > 5) {
                val cancelled = bookingRepository.countBySalonMasterIdInAndStatusAndCreatedAtAfter(
                    masterIds, "CANCELLED", thirtyDaysAgo,
                )
                val rate = cancelled.toDouble() / recentCount
                if (rate > 0.3) {
                    alerts.add(
                        SalonAlertDto(
                            type = SalonAlertType.HIGH_CANCELLATION_RATE,
                            severity = SalonAlertSeverity.CRITICAL,
                            message = "Процент отмен ${(rate * 100).toInt()}% (> 30%)",
                            salonId = salonId,
                            detectedAt = now,
                        ),
                    )
                } else if (rate > 0.15) {
                    alerts.add(
                        SalonAlertDto(
                            type = SalonAlertType.HIGH_CANCELLATION_RATE,
                            severity = SalonAlertSeverity.WARNING,
                            message = "Процент отмен ${(rate * 100).toInt()}% (> 15%)",
                            salonId = salonId,
                            detectedAt = now,
                        ),
                    )
                }
            }
        }

        return alerts.sortedByDescending { it.severity.ordinal }
    }

    fun getAlertsForAllSalons(): List<SalonAlertDto> {
        val activeSalons = salonRepository.findAllByIsActiveTrue(PageRequest.of(0, 500)).content
        return activeSalons.flatMap { getAlertsForSalon(it.id!!) }
    }
}
