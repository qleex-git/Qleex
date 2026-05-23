package com.qleex.auth.registration

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PostConstruct
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant

/**
 * Micrometer gauge publishing the count of registration_pending_tokens rows
 * that are both unconsumed AND not yet expired. Backs the
 * `RegistrationPendingRunaway` Prometheus alert in
 * `deploy/monitoring/prometheus/rules/auth-consent.yml`.
 *
 * Why "active" (not just "unconsumed"): the cleanup scheduler runs hourly,
 * so expired-but-not-purged rows can accumulate for up to ~60 min. Counting
 * them in the gauge would cause the alert to false-positive during normal
 * abandonment under any cleanup delay.
 *
 * Scrape semantics: Micrometer polls on every scrape (typical 15s). The
 * partial index `idx_reg_pending_expires_at` covers `consumed_at IS NULL`;
 * the additional `expires_at >= now` predicate falls back to index-scan
 * with a date filter — still cheap.
 */
@Component
class RegistrationPendingTokenMetrics(
    private val repository: RegistrationPendingTokenRepository,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    @PostConstruct
    fun register() {
        Gauge.builder("registration.pending.tokens.live", this) { self ->
            // Defensive — a DB hiccup must not cascade into Prometheus
            // scrape errors. Return 0 and let DB-health alerts catch it.
            runCatching { self.repository.countLiveActive(Instant.now(self.clock)).toDouble() }
                .getOrDefault(0.0)
        }
            .description("Unconsumed-and-not-yet-expired registration_pending_tokens row count")
            .register(meterRegistry)
    }
}
