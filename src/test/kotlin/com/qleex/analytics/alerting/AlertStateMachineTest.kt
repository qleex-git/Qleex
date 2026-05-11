package com.qleex.analytics.alerting

import com.qleex.analytics.dto.HealthIndicator
import com.qleex.analytics.dto.OperationalHealthDto
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AlertStateMachineTest {

    @Mock
    lateinit var repository: AlertIncidentRepository

    private val props = AlertingProperties(
        enabled = true,
        adminChatIds = listOf(123L),
        graceEvaluations = 2,
        maxNotificationRetries = 3,
        policyVersion = 1,
    )

    private lateinit var stateMachine: AlertStateMachine

    @BeforeEach
    fun setUp() {
        whenever(repository.save(any<AlertIncident>())).thenAnswer { it.arguments[0] }
        stateMachine = AlertStateMachine(repository, props, Clock.systemUTC())
    }

    private fun health(vararg indicators: HealthIndicator) = OperationalHealthDto(
        status = if (indicators.any { it.severity == "critical" }) "critical"
        else if (indicators.any { it.severity == "warning" }) "warning"
        else "healthy",
        indicators = indicators.toList(),
        outboxOldestMinutes = null,
        generatedAt = Instant.now(),
    )

    private fun indicator(
        name: String = "stuck_creating_payments",
        value: Long = 10,
        threshold: Long = 5,
        severity: String = "warning",
    ) = HealthIndicator(name = name, value = value, threshold = threshold, severity = severity)

    private fun existingIncident(
        name: String = "stuck_creating_payments",
        severity: String = "warning",
        graceRemaining: Int = 2,
    ) = AlertIncident(
        indicatorName = name,
        severity = severity,
        currentValue = 10,
        threshold = 5,
        policyVersion = 1,
        graceRemaining = graceRemaining,
    )

    @Test
    fun `creates new incident on warning severity`() {
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(null)

        val results = stateMachine.evaluate(health(indicator(severity = "warning")), 1)

        assertEquals(1, results.size)
        assertEquals(AlertTransition.NEW, results[0].first)
        assertEquals("warning", results[0].second.severity)
        verify(repository).save(any<AlertIncident>())
    }

    @Test
    fun `creates new incident on critical severity with correct graceRemaining`() {
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(null)

        val results = stateMachine.evaluate(health(indicator(severity = "critical")), 1)

        assertEquals(1, results.size)
        assertEquals(AlertTransition.NEW, results[0].first)
        assertEquals("critical", results[0].second.severity)
        assertEquals(props.graceEvaluations, results[0].second.graceRemaining)
    }

    @Test
    fun `returns UNCHANGED for same severity existing incident`() {
        val existing = existingIncident(severity = "warning")
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(existing)

        val results = stateMachine.evaluate(health(indicator(severity = "warning")), 1)

        assertEquals(1, results.size)
        assertEquals(AlertTransition.UNCHANGED, results[0].first)
    }

    @Test
    fun `escalates warning to critical`() {
        val existing = existingIncident(severity = "warning")
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(existing)

        val results = stateMachine.evaluate(health(indicator(severity = "critical", value = 20)), 1)

        assertEquals(1, results.size)
        assertEquals(AlertTransition.ESCALATED, results[0].first)
        assertEquals("critical", results[0].second.severity)
    }

    @Test
    fun `downgrades critical to warning`() {
        val existing = existingIncident(severity = "critical")
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(existing)

        val results = stateMachine.evaluate(health(indicator(severity = "warning")), 1)

        assertEquals(1, results.size)
        assertEquals(AlertTransition.DOWNGRADED, results[0].first)
        assertEquals("warning", results[0].second.severity)
    }

    @Test
    fun `grace countdown on healthy with open incident`() {
        val existing = existingIncident(graceRemaining = 2)
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(existing)

        val results = stateMachine.evaluate(health(indicator(severity = "healthy")), 1)

        assertEquals(1, results.size)
        assertEquals(AlertTransition.UNCHANGED, results[0].first)
        assertEquals(1, results[0].second.graceRemaining)
        assertNull(results[0].second.resolvedAt)
    }

    @Test
    fun `resolves when grace reaches zero`() {
        val existing = existingIncident(graceRemaining = 1)
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(existing)

        val results = stateMachine.evaluate(health(indicator(severity = "healthy")), 1)

        assertEquals(1, results.size)
        assertEquals(AlertTransition.RESOLVED, results[0].first)
        assertNotNull(results[0].second.resolvedAt)
        assertEquals(0, results[0].second.graceRemaining)
    }

    @Test
    fun `resets grace on non-healthy re-evaluation`() {
        val existing = existingIncident(severity = "warning", graceRemaining = 1)
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(existing)

        val results = stateMachine.evaluate(health(indicator(severity = "warning")), 1)

        assertEquals(1, results.size)
        assertEquals(props.graceEvaluations, results[0].second.graceRemaining)
    }

    @Test
    fun `startedAt unchanged on escalation`() {
        val existing = existingIncident(severity = "warning")
        val originalStartedAt = existing.startedAt
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(existing)

        val results = stateMachine.evaluate(health(indicator(severity = "critical")), 1)

        assertEquals(AlertTransition.ESCALATED, results[0].first)
        assertEquals(originalStartedAt, results[0].second.startedAt)
    }

    @Test
    fun `policyVersion stored at creation time`() {
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(null)

        val results = stateMachine.evaluate(health(indicator(severity = "warning")), 42)

        assertEquals(42, results[0].second.policyVersion)
    }

    @Test
    fun `multiple indicators evaluated independently`() {
        val existingA = existingIncident(name = "stuck_creating_payments", severity = "warning")
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("stuck_creating_payments")).thenReturn(existingA)
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull("outbox_backlog")).thenReturn(null)

        val results = stateMachine.evaluate(
            health(
                indicator(name = "stuck_creating_payments", severity = "warning"),
                indicator(name = "outbox_backlog", severity = "critical", value = 100, threshold = 50),
            ),
            1,
        )

        assertEquals(2, results.size)
        val transitionMap = results.associate { it.second.indicatorName to it.first }
        assertEquals(AlertTransition.UNCHANGED, transitionMap["stuck_creating_payments"])
        assertEquals(AlertTransition.NEW, transitionMap["outbox_backlog"])
    }

    @Test
    fun `healthy with no incident returns empty`() {
        whenever(repository.findByIndicatorNameAndResolvedAtIsNull(any())).thenReturn(null)

        val results = stateMachine.evaluate(
            health(indicator(severity = "healthy")),
            1,
        )

        assertTrue(results.isEmpty())
    }
}
