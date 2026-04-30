package com.qleex.chaos

import com.qleex.featureflags.FeatureFlagService
import io.micrometer.core.instrument.MeterRegistry
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Profile
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException
import java.security.SecureRandom

/**
 * Chaos Monkey-lite. Active in `staging` profile only; in prod the
 * bean isn't created. Behind a feature flag (`chaos.injector.enabled`)
 * so it can be flipped on/off without redeploy.
 *
 * Two modes per call:
 *   - With probability `chaos.injector.error-rate` (default 0.01 = 1%),
 *     throw HTTP 500. Verifies retry / circuit-breaker behaviour in
 *     the rest of the stack.
 *   - With probability `chaos.injector.latency-rate` (default 0.01),
 *     sleep `chaos.injector.latency-ms` (default 500ms). Verifies
 *     timeout / slow-call thresholds.
 *
 * Targets every public method of every `@RestController` in the
 * `com.qleex` package. Adjust pointcut if false positives matter (e.g.
 * exclude `/actuator`).
 *
 * Metrics: `chaos.injected_total{kind="error"|"latency"}` counters
 * for Grafana drill-down. Logged at INFO.
 */
@Aspect
@Component
@Profile("staging")
class ChaosInjectorAspect(
    private val featureFlags: FeatureFlagService,
    private val meterRegistry: MeterRegistry,
    @Value("\${chaos.injector.error-rate:0.01}") private val errorRate: Double,
    @Value("\${chaos.injector.latency-rate:0.01}") private val latencyRate: Double,
    @Value("\${chaos.injector.latency-ms:500}") private val latencyMs: Long,
) {
    private val log = LoggerFactory.getLogger(ChaosInjectorAspect::class.java)

    // SecureRandom because trivial Random has the same seed across JVM
    // restarts under some configs — we want chaos to be reproducible
    // statistically, not deterministically.
    private val rnd = SecureRandom()

    @Around(
        "execution(public * com.qleex..*Controller.*(..)) " +
            "&& !execution(* org.springframework..*(..))"
    )
    fun maybeInjectChaos(pjp: ProceedingJoinPoint): Any? {
        if (!featureFlags.isEnabled("chaos.injector.enabled", default = false)) {
            return pjp.proceed()
        }

        val signature = "${pjp.signature.declaringType.simpleName}.${pjp.signature.name}"

        if (rnd.nextDouble() < errorRate) {
            meterRegistry.counter("chaos.injected_total", "kind", "error").increment()
            log.info("[chaos] injecting 500 on {}", signature)
            throw ResponseStatusException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Chaos-injected 500 (staging only). Disable via app.feature-flags.chaos.injector.enabled=false."
            )
        }

        if (rnd.nextDouble() < latencyRate) {
            meterRegistry.counter("chaos.injected_total", "kind", "latency").increment()
            log.info("[chaos] injecting +{}ms on {}", latencyMs, signature)
            Thread.sleep(latencyMs)
        }

        return pjp.proceed()
    }
}
