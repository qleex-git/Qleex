package com.qleex.auth

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Single source of truth for the `app.auth.phone.enabled` runtime gate.
 *
 * Use [require] in `AuthController` phone endpoints; the controller is responsible
 * for emitting the disabled-hit audit + metric BEFORE this throws so observability
 * captures the call regardless of whether it reached the 404 path.
 *
 * The bean prints its effective state on boot so operators can confirm the flag
 * via container logs without hitting `/actuator/info`.
 */
@Component
class PhoneAuthFeatureFlag(private val props: PhoneAuthProperties) {
    private val log = LoggerFactory.getLogger(PhoneAuthFeatureFlag::class.java)

    val isEnabled: Boolean get() = props.enabled

    /** Throws [PhoneAuthDisabledException] (→ HTTP 404) when phone-auth is OFF. */
    fun require() {
        if (!props.enabled) throw PhoneAuthDisabledException()
    }

    @PostConstruct
    fun logState() {
        if (props.enabled) {
            log.info("phone-auth=enabled (app.auth.phone.enabled=true) — SmsSenderStartupValidator active on prod/staging")
        } else {
            log.info("phone-auth=disabled (app.auth.phone.enabled=false) — sms-validator skipped, /auth/phone/* return 404")
        }
    }
}
