package com.qleex.notifications.transport

import com.qleex.security.LogSanitizer
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

/**
 * Dev / test / e2e transport. Writes every send to the application log so a developer can see
 * exactly what would have hit Yandex Cloud Postbox (subject, headers, tracking state, the
 * envelope's `to` address) without dispatching a real network call.
 *
 * Replaces the previous `MockEmailSender` whose payload was a single body string — the new
 * envelope carries headers + tags + configurationSet that an operator wants to see during a
 * smoke test.
 *
 * OTP code masking (`LogSanitizer.maskOtp`) is preserved from the predecessor: the body of an
 * OTP email is regex-stripped to `******` before the line lands in the log so a copy-paste of
 * the dev log never exposes a code that's still valid for the next 5 minutes.
 *
 * Active under the `local`, `test`, and `e2e` Spring profiles. Production explicitly does NOT
 * include these profiles, so the bean is absent and `YandexPostboxEmailProvider` is the only
 * `EmailProvider` candidate.
 */
@Component
@Profile("local", "test", "e2e")
class MockEmailProvider : EmailProvider {
    private val log = LoggerFactory.getLogger(MockEmailProvider::class.java)

    override fun send(email: OutgoingEmail): EmailSendResult {
        email.requireCompleteHeaders()

        val sanitisedHtml = LogSanitizer.maskOtp(email.htmlBody)
        val sanitisedPlain = LogSanitizer.maskOtp(email.plainBody)

        // Inline email mask: keep the first character of the local part for context, hide the
        // rest. Domain stays visible — useful for spotting cross-client smoke-test sends.
        val maskedTo = email.to.substringBefore('@').let { local ->
            (local.firstOrNull()?.toString() ?: "?") + "***@" + email.to.substringAfter('@', "")
        }

        log.info(
            "[MockEmailProvider] would-send to={} from={} replyTo={} subject={} " +
                "configurationSet={} tags={} headers={} deliveryId={} " +
                "htmlSize={} plainSize={}",
            maskedTo,
            email.from,
            email.replyTo,
            email.subject,
            email.configurationSet.postboxName,
            email.tags,
            email.headers,
            email.deliveryId,
            sanitisedHtml.length,
            sanitisedPlain.length,
        )

        return EmailSendResult(
            status = SendStatus.SENT,
            providerMessageId = "mock-${email.deliveryId}@qleex.local",
            errorCode = null,
            errorMessage = null,
        )
    }
}
