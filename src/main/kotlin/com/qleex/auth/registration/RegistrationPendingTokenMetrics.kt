package com.qleex.auth.registration

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import jakarta.annotation.PostConstruct
import org.springframework.stereotype.Component

/**
 * Micrometer gauge that publishes the live (unconsumed, still-active) count
 * of `registration_pending_tokens` rows. Backs the
 * `RegistrationPendingRunaway` Prometheus alert defined in
 * `deploy/monitoring/prometheus/rules/auth-consent.yml`.
 *
 * Scrape semantics: Micrometer polls the supplier on every scrape (typical
 * cadence 15s). The repository query is `SELECT COUNT(*) WHERE consumed_at
 * IS NULL` — backed by the UNIQUE partial index
 * `uq_reg_pending_active_per_identifier`, so the count is index-only and
 * cheap even with thousands of rows.
 */
@Component
class RegistrationPendingTokenMetrics(
    private val repository: RegistrationPendingTokenRepository,
    private val meterRegistry: MeterRegistry,
) {
    @PostConstruct
    fun register() {
        Gauge.builder("registration.pending.tokens.live", repository) { repo ->
            // Defensive — a DB hiccup must not cascade into Prometheus
            // scrape errors. Return 0 and let DB-health alerts catch it.
            runCatching { repo.countLiveUnconsumed().toDouble() }.getOrDefault(0.0)
        }
            .description("Unconsumed-and-still-active registration_pending_tokens row count")
            .register(meterRegistry)
    }
}
