package com.qleex.analytics.telemetry

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.springframework.stereotype.Component

@Component
class ExternalApiMetrics(private val meterRegistry: MeterRegistry) {

    /** Bounded provider set. Call sites MUST use these constants. */
    object Providers {
        const val TBANK = "tbank"
        const val EMAIL = "email"
        const val SMS = "sms"
    }

    /** Bounded operation set per provider. */
    object Operations {
        const val CREATE_PAYMENT = "createPayment"
        const val CAPTURE_PAYMENT = "capturePayment"
        const val CANCEL_PAYMENT = "cancelPayment"
        const val REFUND_PAYMENT = "refundPayment"
        const val GET_STATUS = "getStatus"
        const val BIND_CARD = "bindCard"
        const val SEND_EMAIL = "sendEmail"
        const val SEND_SMS = "sendSms"
    }

    private object Outcomes {
        const val SUCCESS = "success"
        const val FAILURE = "failure"
        const val TIMEOUT = "timeout"
    }

    /**
     * Records duration and outcome for an external API call.
     *
     * Semantics:
     * - Timer is per-attempt (each retry gets its own sample; sleep/backoff excluded)
     * - Error counter increments per failed attempt (not only terminal failure)
     * - Timeout classified by exception type hierarchy (see [isTimeout])
     */
    fun <T> record(provider: String, operation: String, block: () -> T): T {
        val sample = Timer.start(meterRegistry)
        return try {
            val result = block()
            sample.stop(timer(provider, operation, Outcomes.SUCCESS))
            result
        } catch (e: Exception) {
            val outcome = if (isTimeout(e)) Outcomes.TIMEOUT else Outcomes.FAILURE
            sample.stop(timer(provider, operation, outcome))
            meterRegistry.counter(
                MetricNames.EXTERNAL_API_ERRORS,
                "provider", provider, "operation", operation, "outcome", outcome,
            ).increment()
            throw e
        }
    }

    private fun timer(provider: String, operation: String, outcome: String): Timer =
        Timer.builder(MetricNames.EXTERNAL_API_DURATION)
            .tag("provider", provider)
            .tag("operation", operation)
            .tag("outcome", outcome)
            .register(meterRegistry)

    private fun isTimeout(e: Exception): Boolean {
        val cause = e.cause ?: e
        return cause is java.net.SocketTimeoutException
            || cause is java.net.http.HttpTimeoutException
            || cause is java.net.http.HttpConnectTimeoutException
            || (cause is org.springframework.web.client.ResourceAccessException
                && cause.cause is java.net.SocketTimeoutException)
    }
}
