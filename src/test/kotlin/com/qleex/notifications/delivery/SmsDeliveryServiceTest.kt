package com.qleex.notifications.delivery

import com.qleex.auth.sender.SenderException
import com.qleex.auth.sender.SmsSender
import com.qleex.notifications.enums.FailureClass
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class SmsDeliveryServiceTest {

    private val smsSender: SmsSender = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val service = SmsDeliveryService(smsSender, meterRegistry)

    @Test
    fun `successful send returns Sent`() {
        val result = service.send("+79991234567", "Test message", "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Sent)
        verify(smsSender).sendSms("+79991234567", "Test message")
    }

    @Test
    fun `SenderException maps to TRANSIENT`() {
        whenever(smsSender.sendSms(any(), any()))
            .thenThrow(SenderException("sms", "500", "Server error", null))

        val result = service.send("+79991234567", "Test message", "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.PERMANENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `rate limit error maps to RATE_LIMITED`() {
        whenever(smsSender.sendSms(any(), any()))
            .thenThrow(SenderException("sms", null, "Rate limit exceeded", null))

        val result = service.send("+79991234567", "Test message", "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.RATE_LIMITED, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `invalid phone maps to INVALID_RECIPIENT`() {
        whenever(smsSender.sendSms(any(), any()))
            .thenThrow(SenderException("sms", null, "Invalid phone number", null))

        val result = service.send("123", "Test message", "BOOKING_CONFIRMED")

        assertTrue(result is DeliveryResult.Failed)
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `smsc_ru error_code 1 (auth) maps to PERMANENT`() {
        whenever(smsSender.sendSms(any(), any()))
            .thenThrow(SenderException("smsc_ru", "1", "auth error", null))

        val result = service.send("+79991234567", "x", "BOOKING_CONFIRMED")
        assertEquals(FailureClass.PERMANENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `smsc_ru error_code 4 (IP blocked) maps to PERMANENT not TRANSIENT`() {
        // Regression-pin: the legacy digit-prefix heuristic mapped any
        // "4..." to TRANSIENT. With smsc.ru's 1..9 single-digit codes,
        // "4" actually means "IP blocked by smsc.ru" which is a hard
        // ops issue (apikey IP-allowlist mismatch) — retry won't help.
        whenever(smsSender.sendSms(any(), any()))
            .thenThrow(SenderException("smsc_ru", "4", "IP blocked", null))

        val result = service.send("+79991234567", "x", "BOOKING_CONFIRMED")
        assertEquals(FailureClass.PERMANENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `smsc_ru error_code 6 (carrier delivery failed) maps to TRANSIENT`() {
        // smsc.ru got the message but the carrier dropped it. We were
        // billed; the user gets to retry on a different carrier window.
        whenever(smsSender.sendSms(any(), any()))
            .thenThrow(SenderException("smsc_ru", "6", "carrier failed", null))

        val result = service.send("+79991234567", "x", "BOOKING_CONFIRMED")
        assertEquals(FailureClass.TRANSIENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `smsc_ru error_code 7 (invalid phone) maps to INVALID_RECIPIENT`() {
        whenever(smsSender.sendSms(any(), any()))
            .thenThrow(SenderException("smsc_ru", "7", "invalid phone", null))

        val result = service.send("+79991234567", "x", "BOOKING_CONFIRMED")
        assertEquals(FailureClass.INVALID_RECIPIENT, (result as DeliveryResult.Failed).failureClass)
    }

    @Test
    fun `smsc_ru error_code 9 (throttle) maps to RATE_LIMITED`() {
        whenever(smsSender.sendSms(any(), any()))
            .thenThrow(SenderException("smsc_ru", "9", "too many concurrent requests", null))

        val result = service.send("+79991234567", "x", "BOOKING_CONFIRMED")
        assertEquals(FailureClass.RATE_LIMITED, (result as DeliveryResult.Failed).failureClass)
    }
}
