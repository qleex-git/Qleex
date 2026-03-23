package com.qleex.analytics.alerting

import com.qleex.analytics.dto.HealthIndicator
import com.qleex.analytics.dto.OperationalHealthDto
import com.qleex.analytics.health.HealthFactCollector
import com.qleex.analytics.health.HealthPolicyEvaluator
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Instant

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AlertEvaluationSchedulerTest {

    @Mock lateinit var executor: ScheduledJobExecutor
    @Mock lateinit var collector: HealthFactCollector
    @Mock lateinit var evaluator: HealthPolicyEvaluator
    @Mock lateinit var stateMachine: AlertStateMachine
    @Mock lateinit var notificationSender: AlertNotificationSender

    private fun scheduler(enabled: Boolean = true): AlertEvaluationScheduler {
        val props = AlertingProperties(
            enabled = enabled,
            adminChatIds = listOf(123L),
            graceEvaluations = 2,
            maxNotificationRetries = 3,
            policyVersion = 1,
        )
        return AlertEvaluationScheduler(executor, collector, evaluator, stateMachine, notificationSender, props)
    }

    private val healthFacts = HealthFactCollector.HealthFacts(
        stuckCreatingPayments = 0,
        stuckPendingPayments = 0,
        stuckAuthorizedPayments = 0,
        outboxBacklog = 0,
        outboxOldestMinutes = null,
        unconfirmedStaleBookings = 0,
        failedDeliveries24h = 0,
        pendingPayouts = 0,
        webhookBacklog = 0,
    )

    private val healthDto = OperationalHealthDto(
        status = "healthy",
        indicators = emptyList(),
        outboxOldestMinutes = null,
        generatedAt = Instant.now(),
    )

    @BeforeEach
    fun setUp() {
        // Make executor run the block synchronously
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        whenever(collector.collect()).thenReturn(healthFacts)
        whenever(evaluator.evaluate(any())).thenReturn(healthDto)
        whenever(stateMachine.evaluate(any(), any())).thenReturn(emptyList())
    }

    @Test
    fun `evaluate calls collector then evaluator then state machine then sender`() {
        val sched = scheduler()

        sched.evaluate()

        verify(collector).collect()
        verify(evaluator).evaluate(healthFacts)
        verify(stateMachine).evaluate(eq(healthDto), eq(1))
    }

    @Test
    fun `evaluate skips when disabled`() {
        val sched = scheduler(enabled = false)

        sched.evaluate()

        verify(collector, never()).collect()
        verify(executor, never()).execute<Unit>(any(), any())
    }

    @Test
    fun `evaluate uses ScheduledJobExecutor`() {
        val sched = scheduler()

        sched.evaluate()

        verify(executor).execute<Unit>(any(), any())
    }

    @Test
    fun `only non-UNCHANGED transitions trigger sender`() {
        val newIncident = AlertIncident(
            indicatorName = "test_new",
            severity = "warning",
            currentValue = 10,
            threshold = 5,
            policyVersion = 1,
            graceRemaining = 2,
        )
        val unchangedIncident = AlertIncident(
            indicatorName = "test_unchanged",
            severity = "warning",
            currentValue = 6,
            threshold = 5,
            policyVersion = 1,
            graceRemaining = 2,
        )
        whenever(stateMachine.evaluate(any(), any())).thenReturn(
            listOf(
                AlertTransition.NEW to newIncident,
                AlertTransition.UNCHANGED to unchangedIncident,
            ),
        )
        val sched = scheduler()

        sched.evaluate()

        verify(notificationSender, times(1)).send(eq(AlertTransition.NEW), eq(newIncident))
        verify(notificationSender, never()).send(eq(AlertTransition.UNCHANGED), any())
    }
}
