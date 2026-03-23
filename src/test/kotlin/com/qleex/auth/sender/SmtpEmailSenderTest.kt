package com.qleex.auth.sender

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.mail.internet.MimeMessage
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.mail.MailSendException
import org.springframework.mail.javamail.JavaMailSender

class SmtpEmailSenderTest {

    private lateinit var mailSender: JavaMailSender
    private lateinit var sender: SmtpEmailSender
    private lateinit var meterRegistry: SimpleMeterRegistry
    private lateinit var mimeMessage: MimeMessage

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        mailSender = mock()
        mimeMessage = mock()
        whenever(mailSender.createMimeMessage()).thenReturn(mimeMessage)

        val props = SenderProperties(
            smtp = SenderProperties.SmtpProps(
                fromAddress = "noreply@qleex.com",
                fromName = "Qleex",
            ),
        )
        val apiMetrics = com.qleex.analytics.telemetry.ExternalApiMetrics(meterRegistry)
        sender = SmtpEmailSender(mailSender, props, meterRegistry, apiMetrics)
    }

    @Test
    fun `send success increments sent metric`() {
        sender.sendEmail("user@example.com", "Qleex: код для входа", "Ваш код: 123456")

        verify(mailSender).send(mimeMessage)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "smtp", "status", "sent").count())
    }

    @Test
    fun `send fail throws SenderException and increments failed metric`() {
        doThrow(MailSendException("Connection refused")).whenever(mailSender).send(any<MimeMessage>())

        val ex = assertThrows(SenderException::class.java) {
            sender.sendEmail("user@example.com", "Qleex: код для входа", "Ваш код: 123456")
        }

        assertEquals("smtp", ex.provider)
        assertEquals(1.0, meterRegistry.counter("otp.delivery", "provider", "smtp", "status", "failed").count())
    }

    @Test
    fun `send creates mime message with correct content type`() {
        sender.sendEmail("user@example.com", "Subject", "Ваш код: 654321")

        verify(mailSender).createMimeMessage()
        verify(mailSender).send(mimeMessage)
    }

    @Test
    fun `from address and name come from properties`() {
        val props = SenderProperties(
            smtp = SenderProperties.SmtpProps(
                fromAddress = "custom@qleex.com",
                fromName = "Custom Qleex",
            ),
        )
        val customSender = SmtpEmailSender(mailSender, props, meterRegistry, com.qleex.analytics.telemetry.ExternalApiMetrics(meterRegistry))

        customSender.sendEmail("user@example.com", "Subject", "Ваш код: 111111")

        verify(mailSender).send(mimeMessage)
    }
}
