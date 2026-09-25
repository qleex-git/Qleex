package com.qleex.notifications.delivery

import com.qleex.auth.IdentifierMasker
import com.qleex.auth.sender.SenderException
import com.qleex.auth.sender.SmsSender
import com.qleex.notifications.enums.FailureClass
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * W12.E #1: `smsSender` is nullable so the application can boot in profiles
 * (or environments) where no SMS provider is configured — `MockSmsSender` is
 * `@Profile("local","test","e2e")` and `SmscRuSender` is gated by
 * `@ConditionalOnProperty("app.auth.senders.smsc-ru.enabled", havingValue = "true")`.
 * If neither bean is registered (e.g. prod started with `SMSC_RU_ENABLED=false`)
 * this service still wires up; calls return `Failed(PERMANENT)` with a clear
 * tag so retries don't pile up. `SmsSenderStartupValidator` separately
 * fails the prod boot fast if no real provider is wired, so we never
 * silently swallow user-facing OTP traffic in production.
 */
@Service
class SmsDeliveryService(
    private val smsSender: SmsSender?,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(SmsDeliveryService::class.java)

    fun send(to: String, text: String, eventType: String): DeliveryResult {
        val sender = smsSender ?: run {
            log.error(
                "SMS delivery dropped — no SmsSender bean configured (eventType={}). " +
                    "Set SMSC_RU_ENABLED=true and supply credentials in prod.",
                eventType,
            )
            meterRegistry.counter(
                "notification.sms", "eventType", eventType, "status", "no_sender",
            ).increment()
            return DeliveryResult.Failed(FailureClass.PERMANENT, "no SMS sender configured")
        }
        return try {
            sender.sendSms(to, text)
            meterRegistry.counter("notification.sms", "eventType", eventType, "status", "sent").increment()
            DeliveryResult.Sent()
        } catch (e: SenderException) {
            val fc = classifyError(e)
            log.warn("SMS delivery failed: to={}, eventType={}, class={}, error={}", IdentifierMasker.mask(to), eventType, fc, e.message)
            meterRegistry.counter("notification.sms", "eventType", eventType, "status", "failed").increment()
            DeliveryResult.Failed(fc, e.message ?: "Unknown error")
        } catch (e: Exception) {
            log.warn("SMS delivery failed (unexpected): to={}, eventType={}, error={}", IdentifierMasker.mask(to), eventType, e.message)
            meterRegistry.counter("notification.sms", "eventType", eventType, "status", "failed").increment()
            DeliveryResult.Failed(FailureClass.TRANSIENT, e.message ?: "Unknown error")
        }
    }

    private fun classifyError(e: SenderException): FailureClass = when (e.provider) {
        "smsc_ru" -> classifySmscRu(e.errorCode)
        else -> classifyByMessage(e)
    }

    /**
     * smsc.ru error codes are documented as 1..9 single-digit values
     * (verified 2026-05-09 against https://smsc.ru/api/http/). Map each
     * to the appropriate [FailureClass]:
     *   - 1 / 2 / 4: auth / IP-allowlist issues — operator action required,
     *     retry won't help → PERMANENT (loud alert).
     *   - 3 / 5 / 8: bad request format / data / sender — code-side bug,
     *     retry won't help → PERMANENT.
     *   - 6: smsc.ru sent the SMS but carrier delivery failed (we were
     *     still billed). A different recipient or a retry against a
     *     different operator window can succeed → TRANSIENT.
     *   - 7: invalid phone or email — the recipient itself is the problem
     *     → INVALID_RECIPIENT (don't retry; mark the user/contact bad).
     *   - 9: throttled — backoff and retry → RATE_LIMITED.
     *
     * Note: a digit-prefix heuristic (which we used originally for sms.ru's
     * 100..500 codes) is wrong here because smsc.ru codes are 1..9 — `4`
     * is "IP blocked" (PERMANENT), not "4xx transient".
     */
    private fun classifySmscRu(code: String?): FailureClass = when (code) {
        "1", "2", "3", "4", "5", "8" -> FailureClass.PERMANENT
        "6" -> FailureClass.TRANSIENT
        "7" -> FailureClass.INVALID_RECIPIENT
        "9" -> FailureClass.RATE_LIMITED
        else -> FailureClass.TRANSIENT
    }

    /**
     * Fallback classifier for non-smsc.ru providers (e.g. a future SMS
     * vendor swap, or SenderException raised with no provider tag). Uses
     * a digit-prefix heuristic (5xx PERMANENT, 4xx TRANSIENT) carried
     * over from the previous sms.ru integration, plus simple message
     * keyword matching. Kept in case another provider is wired in
     * without an explicit classifier branch.
     */
    private fun classifyByMessage(e: SenderException): FailureClass = when {
        e.errorCode?.startsWith("5") == true -> FailureClass.PERMANENT
        e.errorCode?.startsWith("4") == true -> FailureClass.TRANSIENT
        e.message?.contains("invalid", ignoreCase = true) == true -> FailureClass.INVALID_RECIPIENT
        e.message?.contains("rate", ignoreCase = true) == true -> FailureClass.RATE_LIMITED
        else -> FailureClass.TRANSIENT
    }
}
