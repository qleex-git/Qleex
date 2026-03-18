package com.qleex.notifications.delivery

import com.qleex.auth.sender.EmailSender
import com.qleex.auth.sender.SenderException
import com.qleex.notifications.enums.FailureClass
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class EmailDeliveryServiceTest {

    private val emailSender: EmailSender = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val service = EmailDeliveryService(emailSender, meterRegistry)

    @Test
    fun `successful send returns Sent with no providerMessageId`() {
        val result = service.send("user@example.com", "Subject", "<b>Hi</b>", "Hi", "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Sent)
        verify(emailSender).sendEmail("user@example.com", "Subject", "<b>Hi</b>", "Hi")
    }

    @Test
    fun `SenderException with 5xx maps to PERMANENT`() {
        whenever(emailSender.sendEmail(any(), any(), any(), any()))
            .thenThrow(SenderException("smtp", "550", "Mailbox not found", null))

        val result = service.send("user@example.com", "Subject", "<b>Hi</b>", "Hi", "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.PERMANENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `SenderException with 4xx maps to TRANSIENT`() {
        whenever(emailSender.sendEmail(any(), any(), any(), any()))
            .thenThrow(SenderException("smtp", "421", "Try again later", null))

        val result = service.send("user@example.com", "Subject", "<b>Hi</b>", "Hi", "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.TRANSIENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `SenderException with invalid maps to INVALID_RECIPIENT`() {
        whenever(emailSender.sendEmail(any(), any(), any(), any()))
            .thenThrow(SenderException("smtp", null, "Invalid email address", null))

        val result = service.send("bad@", "Subject", "<b>Hi</b>", "Hi", "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `unknown exception maps to TRANSIENT`() {
        whenever(emailSender.sendEmail(any(), any(), any(), any()))
            .thenThrow(RuntimeException("Connection timeout"))

        val result = service.send("user@example.com", "Subject", "<b>Hi</b>", "Hi", "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.TRANSIENT, (result as DeliveryResult.Failed).failureClass)
    }
}
