package com.qleex.notifications.delivery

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
            log.warn("SMS delivery failed: to={}, eventType={}, class={}, error={}", to, eventType, fc, e.message)
            meterRegistry.counter("notification.sms", "eventType", eventType, "status", "failed").increment()
            DeliveryResult.Failed(fc, e.message ?: "Unknown error")
        } catch (e: Exception) {
            log.warn("SMS delivery failed (unexpected): to={}, eventType={}, error={}", to, eventType, e.message)
            meterRegistry.counter("notification.sms", "eventType", eventType, "status", "failed").increment()
            DeliveryResult.Failed(FailureClass.TRANSIENT, e.message ?: "Unknown error")
        }
    }

    private fun classifyError(e: SenderException): FailureClass = when {
        e.errorCode?.startsWith("5") == true -> FailureClass.PERMANENT
        e.errorCode?.startsWith("4") == true -> FailureClass.TRANSIENT
        e.message?.contains("invalid", ignoreCase = true) == true -> FailureClass.INVALID_RECIPIENT
        e.message?.contains("rate", ignoreCase = true) == true -> FailureClass.RATE_LIMITED
        else -> FailureClass.TRANSIENT
    }
}
