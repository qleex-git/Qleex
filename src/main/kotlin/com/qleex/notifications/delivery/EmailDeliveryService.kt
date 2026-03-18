package com.qleex.notifications.delivery

import com.qleex.auth.sender.EmailSender
import com.qleex.auth.sender.SenderException
import com.qleex.notifications.enums.FailureClass
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class EmailDeliveryService(
    private val emailSender: EmailSender,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(EmailDeliveryService::class.java)

    fun send(to: String, subject: String, htmlBody: String, plainBody: String, eventType: String): DeliveryResult {
        return try {
            emailSender.sendEmail(to, subject, htmlBody, plainBody)
            meterRegistry.counter("notification.email", "eventType", eventType, "status", "sent").increment()
            DeliveryResult.Sent()
        } catch (e: SenderException) {
            val fc = classifyError(e)
            log.warn("Email delivery failed: to={}, eventType={}, class={}, error={}", to, eventType, fc, e.message)
            meterRegistry.counter("notification.email", "eventType", eventType, "status", "failed").increment()
            DeliveryResult.Failed(fc, e.message ?: "Unknown error")
        } catch (e: Exception) {
            log.warn("Email delivery failed (unexpected): to={}, eventType={}, error={}", to, eventType, e.message)
            meterRegistry.counter("notification.email", "eventType", eventType, "status", "failed").increment()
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
