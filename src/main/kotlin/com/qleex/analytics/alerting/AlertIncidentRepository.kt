package com.qleex.analytics.alerting

import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

interface AlertIncidentRepository : JpaRepository<AlertIncident, UUID> {
    fun findByIndicatorNameAndResolvedAtIsNull(indicatorName: String): AlertIncident?
    fun findAllByResolvedAtIsNull(): List<AlertIncident>
    fun findAllByResolvedAtBetween(from: Instant, to: Instant): List<AlertIncident>
}
