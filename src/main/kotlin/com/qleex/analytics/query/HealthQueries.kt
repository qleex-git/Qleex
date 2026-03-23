package com.qleex.analytics.query

import com.qleex.analytics.dto.OperationalHealthDto
import com.qleex.analytics.health.HealthFactCollector
import com.qleex.analytics.health.HealthPolicyEvaluator
import org.springframework.stereotype.Component

/**
 * Thin orchestrator: collects raw facts, then evaluates against policy.
 * All DB queries are in HealthFactCollector.
 * All threshold/severity logic is in HealthPolicyEvaluator.
 */
@Component
class HealthQueries(
    private val factCollector: HealthFactCollector,
    private val policyEvaluator: HealthPolicyEvaluator,
) {
    fun getOperationalHealth(): OperationalHealthDto {
        val facts = factCollector.collect()
        return policyEvaluator.evaluate(facts)
    }
}
