package com.qleex.audit.chain

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuditChainHealthGaugeTest {

    @Mock lateinit var em: EntityManager

    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()

    private fun newGauge(): AuditChainHealthGauge {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        return AuditChainHealthGauge(
            em = em,
            executor = executor,
            meterRegistry = meterRegistry,
            securityIncidentNotifier = mock(),
            clock = java.time.Clock.systemUTC(),
        )
    }

    @Test
    fun `pollProtectionState routes through ScheduledJobExecutor`() {
        val gauge = newGauge()
        val classQuery = mock<Query>()
        whenever(classQuery.singleResult).thenReturn(arrayOf<Any?>(true, true))
        val triggerQuery = mock<Query>()
        whenever(triggerQuery.singleResult).thenReturn('O')
        whenever(em.createNativeQuery(any())).thenReturn(classQuery, triggerQuery)

        gauge.pollProtectionState()

        val configCaptor = argumentCaptor<JobConfig>()
        verify(executor).execute<Unit>(configCaptor.capture(), any())
        assertEquals("audit-chain-health-poll", configCaptor.firstValue.name)
        assertTrue(configCaptor.firstValue.singleton)
    }

    @Test
    fun `gauges set to 1 when all three protections enabled`() {
        val gauge = newGauge()
        val classQuery = mock<Query>()
        whenever(classQuery.singleResult).thenReturn(arrayOf<Any?>(true, true))
        val triggerQuery = mock<Query>()
        whenever(triggerQuery.singleResult).thenReturn('O')
        whenever(em.createNativeQuery(any())).thenReturn(classQuery, triggerQuery)

        gauge.pollProtectionState()

        assertEquals(1.0, gauge.rlsGaugeValue(), 0.01)
        assertEquals(1.0, gauge.forceRlsGaugeValue(), 0.01)
        assertEquals(1.0, gauge.triggerGaugeValue(), 0.01)
    }

    @Test
    fun `trigger gauge drops to 0 when tgenabled is D`() {
        val gauge = newGauge()
        val classQuery = mock<Query>()
        whenever(classQuery.singleResult).thenReturn(arrayOf<Any?>(true, true))
        val triggerQuery = mock<Query>()
        whenever(triggerQuery.singleResult).thenReturn('D')
        whenever(em.createNativeQuery(any())).thenReturn(classQuery, triggerQuery)

        gauge.pollProtectionState()

        assertEquals(1.0, gauge.rlsGaugeValue(), 0.01)
        assertEquals(0.0, gauge.triggerGaugeValue(), 0.01)
    }

    @Test
    fun `inner catch swallows DB errors so gauge stays at last known state`() {
        val gauge = newGauge()
        whenever(em.createNativeQuery(any())).thenThrow(RuntimeException("pg unreachable"))

        // Must not propagate — Prometheus alert fires on the gauge value,
        // not on a thrown executor failure.
        gauge.pollProtectionState()

        // Default 0 (BAD) still — first poll never succeeded.
        assertEquals(0.0, gauge.rlsGaugeValue(), 0.01)
    }

    // Reflection accessors — gauges are private; assertions need read-only peek.
    private fun AuditChainHealthGauge.rlsGaugeValue(): Double = gaugeValue("rls")
    private fun AuditChainHealthGauge.forceRlsGaugeValue(): Double = gaugeValue("force_rls")
    private fun AuditChainHealthGauge.triggerGaugeValue(): Double = gaugeValue("trigger")
    private fun AuditChainHealthGauge.gaugeValue(type: String): Double {
        val gauge = meterRegistry.find("audit_chain.protection.state").tag("type", type).gauge()
            ?: return Double.NaN
        return gauge.value()
    }
}
