package com.qleex.analytics.alerting

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.alerting.dto.AlertIncidentDto
import com.qleex.analytics.alerting.dto.toDto
import com.qleex.common.exception.NotFoundException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class AlertingService(
    private val repository: AlertIncidentRepository,
    private val clock: Clock,
) {

    fun getOpenIncidents(): List<AlertIncidentDto> =
        repository.findAllByResolvedAtIsNull().map { it.toDto() }

    fun getHistory(period: AnalyticsPeriod): List<AlertIncidentDto> =
        repository.findAllByResolvedAtBetween(period.fromInstant, period.toInstant).map { it.toDto() }

    @Transactional
    fun acknowledge(id: UUID, operatorId: UUID): AlertIncidentDto {
        val incident = repository.findById(id)
            .orElseThrow { NotFoundException("Инцидент алерта не найден: $id") }
        if (incident.acknowledgedAt == null) {
            incident.acknowledgedAt = Instant.now(clock)
            incident.acknowledgedBy = operatorId
            repository.save(incident)
        }
        return incident.toDto()
    }
}
