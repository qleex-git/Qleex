package com.qleex.analytics.alerting

import com.qleex.analytics.health.HealthFactCollector
import com.qleex.analytics.health.HealthPolicyEvaluator
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
class AlertEvaluationScheduler(
    private val executor: ScheduledJobExecutor,
    private val collector: HealthFactCollector,
    private val evaluator: HealthPolicyEvaluator,
    private val stateMachine: AlertStateMachine,
    private val sender: AlertNotificationSender,
    private val props: AlertingProperties,
) {

    @Scheduled(fixedDelayString = "\${app.scheduling.health-alert-delay:60000}")
    fun evaluate() {
        if (!props.enabled) return
        executor.execute(
            JobConfig(name = "health-alert-evaluation", lockLease = Duration.ofMinutes(2))
        ) {
            val facts = collector.collect()
            val health = evaluator.evaluate(facts)
            val transitions = stateMachine.evaluate(health, props.policyVersion)
            transitions
                .filter { it.first != AlertTransition.UNCHANGED }
                .forEach { (transition, incident) -> sender.send(transition, incident) }
        }
    }
}
