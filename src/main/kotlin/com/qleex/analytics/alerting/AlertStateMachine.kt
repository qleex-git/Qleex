package com.qleex.analytics.alerting

import com.qleex.analytics.alerting.AlertSeverity.CRITICAL
import com.qleex.analytics.alerting.AlertSeverity.HEALTHY
import com.qleex.analytics.alerting.AlertSeverity.WARNING
import com.qleex.analytics.dto.OperationalHealthDto
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant

/**
 * Stateful alert state machine. Persists incidents and transitions.
 *
 * Explicit rules:
 * - startedAt never changes after creation (survives escalation/downgrade)
 * - policyVersion set at creation, NOT updated on re-evaluation (historical)
 * - Grace initialized to graceEvaluations on CREATE; reset on any non-healthy re-evaluation
 * - Resolution = terminal for that incident; next unhealthy creates a new incident
 * - Indicator absent from evaluation → not evaluated → grace stays unchanged
 * - Duplicate create prevented by partial unique index; DataIntegrityViolationException → fetch + update
 */
@Component
class AlertStateMachine(
    private val repository: AlertIncidentRepository,
    private val props: AlertingProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun evaluate(health: OperationalHealthDto, policyVersion: Int): List<Pair<AlertTransition, AlertIncident>> {
        val results = mutableListOf<Pair<AlertTransition, AlertIncident>>()

        for (indicator in health.indicators) {
            val severity = indicator.severity
            val existing = repository.findByIndicatorNameAndResolvedAtIsNull(indicator.name)

            val pair = processIndicator(indicator.name, severity, indicator.value, indicator.threshold, existing, policyVersion)
            if (pair != null) {
                results.add(pair)
            }
        }
        return results
    }

    private fun processIndicator(
        name: String,
        severity: String,
        value: Long,
        threshold: Long,
        existing: AlertIncident?,
        policyVersion: Int,
    ): Pair<AlertTransition, AlertIncident>? = when {
        // healthy + no incident → no-op
        severity == HEALTHY && existing == null -> null

        // severity + no incident → CREATE
        severity != HEALTHY && existing == null -> createIncident(name, severity, value, threshold, policyVersion)

        // healthy + incident → grace countdown
        severity == HEALTHY && existing != null -> handleGraceCountdown(existing)

        // severity + incident → update
        else -> handleSeverityUpdate(existing!!, severity, value, threshold)
    }

    private fun createIncident(
        name: String,
        severity: String,
        value: Long,
        threshold: Long,
        policyVersion: Int,
    ): Pair<AlertTransition, AlertIncident> {
        val now = Instant.now(clock)
        val incident = AlertIncident(
            indicatorName = name,
            severity = severity,
            currentValue = value,
            threshold = threshold,
            policyVersion = policyVersion,
            graceRemaining = props.graceEvaluations,
            startedAt = now,
            lastEvaluatedAt = now,
        )
        return try {
            repository.save(incident)
            AlertTransition.NEW to incident
        } catch (e: DataIntegrityViolationException) {
            // Partial unique index violation → another evaluation created it concurrently
            log.warn("Concurrent alert creation for '{}', fetching existing", name)
            val fetched = repository.findByIndicatorNameAndResolvedAtIsNull(name)
            if (fetched != null) {
                handleSeverityUpdate(fetched, severity, value, threshold)
            } else {
                log.error("Alert '{}' disappeared after conflict — skipping", name)
                null
            }
        } ?: (AlertTransition.UNCHANGED to incident) // fallback
    }

    private fun handleGraceCountdown(existing: AlertIncident): Pair<AlertTransition, AlertIncident> {
        existing.lastEvaluatedAt = Instant.now(clock)
        existing.graceRemaining--
        return if (existing.graceRemaining <= 0) {
            existing.resolvedAt = Instant.now(clock)
            repository.save(existing)
            AlertTransition.RESOLVED to existing
        } else {
            repository.save(existing)
            AlertTransition.UNCHANGED to existing
        }
    }

    private fun handleSeverityUpdate(
        existing: AlertIncident,
        severity: String,
        value: Long,
        threshold: Long,
    ): Pair<AlertTransition, AlertIncident> {
        existing.lastEvaluatedAt = Instant.now(clock)
        existing.currentValue = value
        existing.threshold = threshold
        existing.graceRemaining = props.graceEvaluations // reset grace on non-healthy

        val transition = when {
            existing.severity == severity -> AlertTransition.UNCHANGED
            severity == CRITICAL && existing.severity == WARNING -> {
                existing.severity = CRITICAL
                AlertTransition.ESCALATED
            }
            severity == WARNING && existing.severity == CRITICAL -> {
                existing.severity = WARNING
                AlertTransition.DOWNGRADED
            }
            else -> AlertTransition.UNCHANGED
        }
        repository.save(existing)
        return transition to existing
    }
}
