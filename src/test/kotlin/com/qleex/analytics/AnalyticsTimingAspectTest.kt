package com.qleex.analytics

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.Signature
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*

class AnalyticsTimingAspectTest {

    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var aspect: AnalyticsTimingAspect

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        aspect = AnalyticsTimingAspect(meterRegistry, QueryGuardrailProperties(slowThresholdMs = 50))
    }

    private fun mockJoinPoint(result: Any? = "ok", throws: Exception? = null): ProceedingJoinPoint {
        val jp = mock<ProceedingJoinPoint>()
        val target = object : Any() {}
        val sig = mock<Signature>()
        whenever(jp.target).thenReturn(target)
        whenever(sig.name).thenReturn("testMethod")
        whenever(jp.signature).thenReturn(sig)
        if (throws != null) {
            whenever(jp.proceed()).thenThrow(throws)
        } else {
            whenever(jp.proceed()).thenReturn(result)
        }
        return jp
    }

    @Test
    fun `timer recorded on success with correct tags`() {
        val jp = mockJoinPoint()
        aspect.timeAnalyticsQuery(jp)

        val timer = meterRegistry.find("qleex.analytics.query.duration")
            .tag("outcome", "success")
            .timer()
        assertNotNull(timer)
        assertEquals(1, timer!!.count())
    }

    @Test
    fun `timer recorded on error with error outcome tag`() {
        val jp = mockJoinPoint(throws = RuntimeException("boom"))

        assertThrows(RuntimeException::class.java) {
            aspect.timeAnalyticsQuery(jp)
        }

        val timer = meterRegistry.find("qleex.analytics.query.duration")
            .tag("outcome", "error")
            .timer()
        assertNotNull(timer)
        assertEquals(1, timer!!.count())
    }

    @Test
    fun `error counter incremented on exception`() {
        val jp = mockJoinPoint(throws = RuntimeException("boom"))

        assertThrows(RuntimeException::class.java) {
            aspect.timeAnalyticsQuery(jp)
        }

        val counter = meterRegistry.find("qleex.analytics.query.errors").counter()
        assertNotNull(counter)
        assertEquals(1.0, counter!!.count())
    }

    @Test
    fun `result is returned from joinPoint`() {
        val jp = mockJoinPoint(result = 42)
        val result = aspect.timeAnalyticsQuery(jp)
        assertEquals(42, result)
    }
}
