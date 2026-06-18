package com.qleex.auth.sender

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * Deploy-time guard that turns a silent smsc.ru credential/IP problem into a
 * loud, actionable log line.
 *
 * [SmsSenderStartupValidator] only checks that credentials are *present* — it
 * cannot tell a real password from a placeholder. So a misconfigured account
 * boots cleanly and then fails on EVERY OTP send at runtime with `error_code 2`
 * ("authorise error") — first noticed by a user hitting a 500. This component
 * closes that gap: once the app is ready it runs a single zero-cost balance
 * preflight ([SmscRuSender.verifyCredentials]) and logs ERROR if auth is
 * rejected, so the problem is visible in the deploy output, not in a support
 * ticket.
 *
 * Deliberately:
 *   - runs on [ApplicationReadyEvent] (after the context is up), NOT in a
 *     `@PostConstruct`, so a slow/unreachable smsc.ru never blocks startup;
 *   - runs on a virtual thread so even the ready-event handler doesn't wait on
 *     the network;
 *   - only WARNs/ERRORs — it never throws. A transient smsc.ru outage at boot
 *     must not crash an otherwise-healthy app, and the failure is recoverable
 *     once credentials/IP are fixed (no redeploy needed to re-check on next
 *     boot). Active only when the smsc.ru provider itself is enabled.
 */
@Component
@ConditionalOnProperty("app.auth.senders.smsc-ru.enabled", havingValue = "true")
class SmscCredentialPreflight(
    private val smscRuSender: SmscRuSender,
) {
    private val log = LoggerFactory.getLogger(SmscCredentialPreflight::class.java)

    @EventListener(ApplicationReadyEvent::class)
    fun preflight() {
        Thread.startVirtualThread {
            val reason = smscRuSender.verifyCredentials()
            if (reason == null) {
                log.info("smsc.ru credential preflight OK — OTP-over-SMS auth is working")
            } else {
                log.error(
                    "smsc.ru credential preflight FAILED ({}). OTP delivery over SMS will fail until fixed. " +
                        "Check: (1) SMSC_RU_LOGIN/SMSC_RU_PASSWORD are the API credentials (smsc.ru has a " +
                        "separate \"API password\" distinct from the cabinet login), (2) the egress IP is in " +
                        "the smsc.ru cabinet IP allow-list, (3) the account is active with a positive balance.",
                    reason,
                )
            }
        }
    }
}
