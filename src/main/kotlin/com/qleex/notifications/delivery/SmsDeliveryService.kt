package com.qleex.notifications.delivery

import com.qleex.auth.sender.SenderException
import com.qleex.auth.sender.SmsSender
import com.qleex.notifications.enums.FailureClass
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class SmsDeliveryService(
    private val smsSender: SmsSender,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(SmsDeliveryService::class.java)

    fun send(to: String, text: String, eventType: String): DeliveryResult {
        return try {
            smsSender.sendSms(to, text)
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
