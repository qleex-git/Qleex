package com.qleex.admin

import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.stereotype.Component

@Component
class AdminSeeder(
    private val props: AdminSeedProperties,
    private val bootstrapService: AdminBootstrapService,
) : ApplicationRunner {

    override fun run(args: ApplicationArguments) {
        if (!props.enabled) {
            logger.debug("[BOOTSTRAP] Admin seed disabled")
            return
        }

        logger.info(
            "[BOOTSTRAP] Admin seed starting (phone={}, email={})",
            props.effectivePhone != null,
            props.effectiveEmail != null,
        )

        val outcome = bootstrapService.seedSuperAdmin(props.effectivePhone, props.effectiveEmail)

        when (outcome) {
            is BootstrapOutcome.Converged ->
                logger.info("[BOOTSTRAP] Admin already converged: userId={}", outcome.userId)
            is BootstrapOutcome.Created ->
                logger.info("[BOOTSTRAP] SUPER_ADMIN created: userId={}", outcome.userId)
            is BootstrapOutcome.Upgraded ->
                logger.info(
                    "[BOOTSTRAP] User upgraded to SUPER_ADMIN: userId={}, from={}",
                    outcome.userId,
                    outcome.previousRole,
                )
            is BootstrapOutcome.LinkedIdentity ->
                logger.info("[BOOTSTRAP] Identity {} linked: userId={}", outcome.provider, outcome.userId)
            is BootstrapOutcome.Conflict -> {
                logger.error("[BOOTSTRAP] CONFLICT — seed aborted: {}", outcome.reason)
                throw IllegalStateException("[BOOTSTRAP] Admin seed conflict: ${outcome.reason}")
            }
            is BootstrapOutcome.InvalidConfig -> {
                logger.error("[BOOTSTRAP] INVALID CONFIG — seed aborted: {}", outcome.reason)
                throw IllegalStateException("[BOOTSTRAP] Admin seed invalid config: ${outcome.reason}")
            }
        }
    }

    companion object {
        private val logger = LoggerFactory.getLogger(AdminSeeder::class.java)
    }
}
