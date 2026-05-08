package com.qleex.auth.sender

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

/**
 * W12.E #1: Fail-fast guard for prod / staging.
 *
 * In `local` / `test` / `e2e` we expect the [MockSmsSender] bean. In
 * `prod` / `staging` we expect either a real [SmsSender] (typically
 * [SmscRuSender], gated by `app.auth.senders.smsc-ru.enabled=true`).
 * If we boot a non-dev profile without an SmsSender, OTP login simply
 * stops working — silently for any user not on Telegram Gateway. That
 * outage is far worse than a refusal to start, so this validator throws
 * at startup with a clear, actionable message.
 *
 * Active only on profiles `prod` / `staging`. The Spring profile machinery
 * picks it up automatically; tests stay green because they run without
 * those profiles activated.
 */
@Component
@Profile("prod", "staging")
class SmsSenderStartupValidator(
    private val smsSender: SmsSender?,
) {
    private val log = LoggerFactory.getLogger(SmsSenderStartupValidator::class.java)

    @PostConstruct
    fun validate() {
        if (smsSender == null) {
            throw IllegalStateException(
                "No SmsSender bean is registered for an active prod/staging profile. " +
                    "OTP login would silently fail. Configure a real provider — set " +
                    "`app.auth.senders.smsc-ru.enabled=true` (env: SMSC_RU_ENABLED=true) and " +
                    "supply SMSC_RU_APIKEY. To intentionally run without SMS in a non-prod " +
                    "environment, deactivate the `prod`/`staging` profile.",
            )
        }
        log.info("SmsSenderStartupValidator: SmsSender bean=${smsSender.javaClass.simpleName} OK")
    }
}
