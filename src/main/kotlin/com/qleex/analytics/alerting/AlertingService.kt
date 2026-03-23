package com.qleex.analytics.alerting

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.analytics.alerting.dto.AlertIncidentDto
import com.qleex.analytics.alerting.dto.toDto
import com.qleex.common.exception.NotFoundException
import org.springframework.stereotype.Service
import java.time.Instant
import java.util.UUID

@Service
class AlertingService(
    private val repository: AlertIncidentRepository,
) {

    fun getOpenIncidents(): List<AlertIncidentDto> =
        repository.findAllByResolvedAtIsNull().map { it.toDto() }

    fun getHistory(period: AnalyticsPeriod): List<AlertIncidentDto> =
        repository.findAllByResolvedAtBetween(period.fromInstant, period.toInstant).map { it.toDto() }

    fun acknowledge(id: UUID, operatorId: UUID): AlertIncidentDto {
        val incident = repository.findById(id)
            .orElseThrow { NotFoundException("Alert incident not found: $id") }
        if (incident.acknowledgedAt == null) {
            incident.acknowledgedAt = Instant.now()
            incident.acknowledgedBy = operatorId
            repository.save(incident)
        }
        return incident.toDto()
    }
}
