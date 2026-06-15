package com.qleex.masters

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Single source of truth for the `app.masters.moderation.enabled` runtime gate.
 *
 * When ON, [com.qleex.masters.MasterProfileService.createProfile] stamps new
 * profiles PENDING (hidden from every public read path until an admin approves).
 * When OFF, profiles are created APPROVED (legacy auto-publish). The flag only
 * governs the create-time stamp — the public visibility predicate hard-requires
 * APPROVED in all cases, so flipping OFF cannot un-hide a profile that's already
 * PENDING/REJECTED/BLOCKED.
 *
 * Prints its effective state on boot so operators can confirm the flag via
 * container logs without hitting /actuator/info (mirrors PhoneAuthFeatureFlag).
 */
@Component
class MasterModerationFeatureFlag(private val props: MasterModerationProperties) {
    private val log = LoggerFactory.getLogger(MasterModerationFeatureFlag::class.java)

    val isEnabled: Boolean get() = props.enabled

    @PostConstruct
    fun logState() {
        if (props.enabled) {
            log.info("master-moderation=enabled (app.masters.moderation.enabled=true) — new profiles go to PENDING; hidden until admin approval.")
        } else {
            log.info("master-moderation=disabled (app.masters.moderation.enabled=false) — new profiles auto-publish as APPROVED (legacy behaviour).")
        }
    }
}
