package com.qleex.analytics.telemetry

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ExternalApiMetricsTest {

    private lateinit var registry: SimpleMeterRegistry
    private lateinit var metrics: ExternalApiMetrics

    @BeforeEach
    fun setUp() {
        registry = SimpleMeterRegistry()
        metrics = ExternalApiMetrics(registry)
    }

    @Test
    fun `record returns result on success and records timer`() {
        val result = metrics.record(ExternalApiMetrics.Providers.TBANK, ExternalApiMetrics.Operations.CREATE_PAYMENT) {
            "ok"
        }

        assertEquals("ok", result)
        val timer = registry.find(MetricNames.EXTERNAL_API_DURATION)
            .tag("provider", "tbank")
            .tag("operation", "createPayment")
            .tag("outcome", "success")
            .timer()
        assertNotNull(timer)
        assertEquals(1, timer!!.count())
    }

    @Test
    fun `record records failure timer and rethrows exception`() {
        assertThrows(RuntimeException::class.java) {
            metrics.record(ExternalApiMetrics.Providers.EMAIL, ExternalApiMetrics.Operations.SEND_EMAIL) {
                throw RuntimeException("send failed")
            }
        }

        val timer = registry.find(MetricNames.EXTERNAL_API_DURATION)
            .tag("outcome", "failure")
            .timer()
        assertNotNull(timer)
        assertEquals(1, timer!!.count())
    }

    @Test
    fun `record classifies SocketTimeoutException as timeout`() {
        assertThrows(Exception::class.java) {
            metrics.record(ExternalApiMetrics.Providers.TBANK, ExternalApiMetrics.Operations.GET_STATUS) {
                throw java.net.SocketTimeoutException("connect timed out")
            }
        }

        val timer = registry.find(MetricNames.EXTERNAL_API_DURATION)
            .tag("outcome", "timeout")
            .timer()
        assertNotNull(timer)
        assertEquals(1, timer!!.count())
    }

    @Test
    fun `record classifies HttpTimeoutException as timeout`() {
        assertThrows(Exception::class.java) {
            metrics.record(ExternalApiMetrics.Providers.TBANK, ExternalApiMetrics.Operations.CREATE_PAYMENT) {
                throw java.net.http.HttpTimeoutException("request timed out")
            }
        }

        val timer = registry.find(MetricNames.EXTERNAL_API_DURATION)
            .tag("outcome", "timeout")
            .timer()
        assertNotNull(timer)
    }

    @Test
    fun `record classifies wrapped SocketTimeout in ResourceAccessException as timeout`() {
        assertThrows(Exception::class.java) {
            metrics.record(ExternalApiMetrics.Providers.SMS, ExternalApiMetrics.Operations.SEND_SMS) {
                throw org.springframework.web.client.ResourceAccessException(
                    "I/O error", java.net.SocketTimeoutException("read timed out")
                )
            }
        }

        val timer = registry.find(MetricNames.EXTERNAL_API_DURATION)
            .tag("outcome", "timeout")
            .timer()
        assertNotNull(timer)
    }

    @Test
    fun `error counter incremented with correct tags on failure`() {
        assertThrows(RuntimeException::class.java) {
            metrics.record(ExternalApiMetrics.Providers.TBANK, ExternalApiMetrics.Operations.CAPTURE_PAYMENT) {
                throw RuntimeException("error")
            }
        }

        val counter = registry.find(MetricNames.EXTERNAL_API_ERRORS)
            .tag("provider", "tbank")
            .tag("operation", "capturePayment")
            .tag("outcome", "failure")
            .counter()
        assertNotNull(counter)
        assertEquals(1.0, counter!!.count())
    }
}
