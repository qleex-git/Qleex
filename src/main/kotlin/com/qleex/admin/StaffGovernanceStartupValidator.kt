package com.qleex.admin

import com.qleex.auth.StaffAuthProperties
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * Dual-control bootstrap guard (Phase 3a). Enabling `app.auth.staff.dual-control-required` with
 * fewer than 2 active SUPER_ADMINs DEADLOCKS high-privilege grants — a sole SUPER_ADMIN can neither
 * self-approve nor be approved by anyone else. We WARN (not fail) at startup so an operator who
 * flips the flag prematurely sees it in the logs without bricking the boot. Runbook: create the 2nd
 * SUPER_ADMIN first, then enable. Inert while the flag is off (the default).
 */
@Component
class StaffGovernanceStartupValidator(
    private val staffAuthProperties: StaffAuthProperties,
    private val userRepository: UserRepository,
) {
    private val log = LoggerFactory.getLogger(StaffGovernanceStartupValidator::class.java)

    @EventListener(ApplicationReadyEvent::class)
    fun validate() {
        if (!staffAuthProperties.dualControlRequired) return
        val supers = userRepository.countActiveByRole(Role.SUPER_ADMIN)
        if (supers < 2) {
            log.warn(
                "app.auth.staff.dual-control-required is ON but only {} active SUPER_ADMIN(s) exist — " +
                    "high-privilege grants will DEADLOCK (a sole SUPER_ADMIN can't approve their own request). " +
                    "Create a 2nd SUPER_ADMIN or disable the flag. See docs/runbooks/staff-auth.md.",
                supers,
            )
        } else {
            log.info("Dual-control enabled with {} active SUPER_ADMINs.", supers)
        }
    }
}
