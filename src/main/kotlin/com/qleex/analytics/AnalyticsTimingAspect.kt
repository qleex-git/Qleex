package com.qleex.analytics

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

@Aspect
@Component
class AnalyticsTimingAspect(
    private val meterRegistry: MeterRegistry,
    private val guardrails: QueryGuardrailProperties,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Around("execution(public * com.qleex.analytics.query..*(..))")
    fun timeAnalyticsQuery(joinPoint: ProceedingJoinPoint): Any? {
        val className = joinPoint.target.javaClass.simpleName
        val methodName = joinPoint.signature.name
        val sample = Timer.start(meterRegistry)

        return try {
            val result = joinPoint.proceed()
            val durationMs = finishTimer(sample, className, methodName, "success")
            if (durationMs > guardrails.slowThresholdMs) {
                log.warn("Slow analytics query: {}.{} took {}ms", className, methodName, durationMs)
            }
            result
        } catch (e: Exception) {
            finishTimer(sample, className, methodName, "error")
            meterRegistry.counter(
                "qleex.analytics.query.errors",
                "class", className, "method", methodName,
            ).increment()
            throw e
        }
    }

    private fun finishTimer(sample: Timer.Sample, cls: String, method: String, outcome: String): Long {
        val timer = Timer.builder("qleex.analytics.query.duration")
            .tag("class", cls)
            .tag("method", method)
            .tag("outcome", outcome)
            .register(meterRegistry)
        return sample.stop(timer) / 1_000_000
    }
}
