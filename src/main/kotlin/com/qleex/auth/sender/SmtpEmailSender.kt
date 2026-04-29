package com.qleex.auth.sender

import io.github.resilience4j.bulkhead.annotation.Bulkhead
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker
import io.github.resilience4j.retry.annotation.Retry
import io.micrometer.core.instrument.MeterRegistry
import jakarta.mail.internet.InternetAddress
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.stereotype.Component

@Component
@Profile("!test & !e2e & !local")
@ConditionalOnProperty("spring.mail.username")
class SmtpEmailSender(
    private val mailSender: JavaMailSender,
    private val props: SenderProperties,
    private val meterRegistry: MeterRegistry,
    private val apiMetrics: com.qleex.analytics.telemetry.ExternalApiMetrics,
) : EmailSender {
    private val log = LoggerFactory.getLogger(SmtpEmailSender::class.java)

    @CircuitBreaker(name = "smtp")
    @Bulkhead(name = "smtp")
    @Retry(name = "smtp")
    override fun sendEmail(to: String, subject: String, body: String) {
        try {
            apiMetrics.record(
                com.qleex.analytics.telemetry.ExternalApiMetrics.Providers.EMAIL,
                com.qleex.analytics.telemetry.ExternalApiMetrics.Operations.SEND_EMAIL,
            ) {
                val message = mailSender.createMimeMessage()
                val helper = MimeMessageHelper(message, true, "UTF-8")
                helper.setFrom(InternetAddress(props.smtp.fromAddress, props.smtp.fromName))
                helper.setTo(to)
                helper.setSubject(subject)
                helper.setText(body, buildHtml(body))
                helper.setReplyTo(props.smtp.replyTo)
                mailSender.send(message)
            }
            meterRegistry.counter("otp.delivery", "provider", "smtp", "status", "sent").increment()
        } catch (e: Exception) {
            meterRegistry.counter("otp.delivery", "provider", "smtp", "status", "failed").increment()
            throw SenderException("smtp", null, "Email send failed: ${e.message}", e)
        }
    }

    @CircuitBreaker(name = "smtp")
    @Bulkhead(name = "smtp")
    @Retry(name = "smtp")
    override fun sendEmail(to: String, subject: String, htmlBody: String, plainBody: String) {
        try {
            apiMetrics.record(
                com.qleex.analytics.telemetry.ExternalApiMetrics.Providers.EMAIL,
                com.qleex.analytics.telemetry.ExternalApiMetrics.Operations.SEND_EMAIL,
            ) {
                val message = mailSender.createMimeMessage()
                val helper = MimeMessageHelper(message, true, "UTF-8")
                helper.setFrom(InternetAddress(props.smtp.fromAddress, props.smtp.fromName))
                helper.setTo(to)
                helper.setSubject(subject)
                helper.setText(plainBody, htmlBody)
                helper.setReplyTo(props.smtp.replyTo)
                mailSender.send(message)
            }
            meterRegistry.counter("otp.delivery", "provider", "smtp", "status", "sent").increment()
        } catch (e: Exception) {
            meterRegistry.counter("otp.delivery", "provider", "smtp", "status", "failed").increment()
            throw SenderException("smtp", null, "Email send failed: ${e.message}", e)
        }
    }

    private fun buildHtml(plainBody: String): String {
        val code = plainBody.replace(Regex("[^\\d]"), "").take(6)
        return """
        <!DOCTYPE html>
        <html><body style="font-family: -apple-system, sans-serif; max-width: 480px; margin: 0 auto; padding: 24px;">
        <div style="text-align: center;">
            <h2 style="color: #1a1a1a; margin-bottom: 8px;">Код для входа</h2>
            <div style="font-size: 32px; font-weight: bold; letter-spacing: 8px; color: #111; padding: 16px 0;
                        background: #f5f5f5; border-radius: 8px; margin: 16px 0;">$code</div>
            <p style="color: #666; font-size: 14px;">Код действителен 5 минут.<br>Если вы не запрашивали код, проигнорируйте это письмо.</p>
        </div>
        </body></html>
            """.trimIndent()
    }
}
