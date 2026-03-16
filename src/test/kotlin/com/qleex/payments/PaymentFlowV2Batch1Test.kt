package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.payments.enums.CaptureMode
import com.qleex.payments.enums.PaymentMode
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit

class PaymentFlowV2Batch1Test {

    // --- Enum tests ---

    @Test
    fun `BookingStatus includes CLIENT_ARRIVED`() {
        assertNotNull(BookingStatus.valueOf("CLIENT_ARRIVED"))
    }

    @Test
    fun `CaptureMode has IMMEDIATE and TWO_STAGE`() {
        assertEquals(2, CaptureMode.entries.size)
        assertNotNull(CaptureMode.valueOf("IMMEDIATE"))
        assertNotNull(CaptureMode.valueOf("TWO_STAGE"))
    }

    @Test
    fun `PaymentMode has FULL_CARD and DEPOSIT_PLUS_CASH`() {
        assertEquals(2, PaymentMode.entries.size)
        assertNotNull(PaymentMode.valueOf("FULL_CARD"))
        assertNotNull(PaymentMode.valueOf("DEPOSIT_PLUS_CASH"))
    }

    @Test
    fun `ProviderPaymentStatus includes WAITING_FOR_CAPTURE`() {
        assertNotNull(ProviderPaymentStatus.valueOf("WAITING_FOR_CAPTURE"))
        assertEquals(4, ProviderPaymentStatus.entries.size)
    }

    // --- CreatePaymentRequest.capture field ---

    @Test
    fun `CreatePaymentRequest capture defaults to true`() {
        val req = CreatePaymentRequest(
            idempotencyKey = java.util.UUID.randomUUID(),
            amountKopecks = 10000,
            description = "test",
            returnUrl = "https://example.com",
        )
        assertTrue(req.capture)
    }

    @Test
    fun `CreatePaymentRequest capture can be set to false`() {
        val req = CreatePaymentRequest(
            idempotencyKey = java.util.UUID.randomUUID(),
            amountKopecks = 10000,
            description = "test",
            returnUrl = "https://example.com",
            capture = false,
        )
        assertFalse(req.capture)
    }

    // --- CreatePaymentResponse.expiresAt ---

    @Test
    fun `CreatePaymentResponse expiresAt defaults to null`() {
        val resp = CreatePaymentResponse(
            externalId = "ext-1",
            status = ProviderPaymentStatus.SUCCEEDED,
            confirmationUrl = null,
        )
        assertNull(resp.expiresAt)
    }

    @Test
    fun `CreatePaymentResponse can carry expiresAt`() {
        val exp = Instant.now().plus(7, ChronoUnit.DAYS)
        val resp = CreatePaymentResponse(
            externalId = "ext-1",
            status = ProviderPaymentStatus.WAITING_FOR_CAPTURE,
            confirmationUrl = null,
            expiresAt = exp,
        )
        assertEquals(exp, resp.expiresAt)
    }

    // --- CaptureResult / CancelResult ---

    @Test
    fun `CaptureResult holds externalId and status`() {
        val result = CaptureResult("ext-1", ProviderPaymentStatus.SUCCEEDED)
        assertEquals("ext-1", result.externalId)
        assertEquals(ProviderPaymentStatus.SUCCEEDED, result.status)
    }

    @Test
    fun `CancelResult holds externalId and status`() {
        val result = CancelResult("ext-1", ProviderPaymentStatus.CANCELED)
        assertEquals("ext-1", result.externalId)
        assertEquals(ProviderPaymentStatus.CANCELED, result.status)
    }

    // --- StubPaymentProviderPort ---

    private val stub = StubPaymentProviderPort()

    @Test
    fun `Stub createPayment with capture=true returns SUCCEEDED`() {
        val resp = stub.createPayment(
            CreatePaymentRequest(
                idempotencyKey = java.util.UUID.randomUUID(),
                amountKopecks = 10000,
                description = "test",
                returnUrl = "https://example.com",
                capture = true,
            )
        )
        assertEquals(ProviderPaymentStatus.SUCCEEDED, resp.status)
        assertNull(resp.expiresAt)
    }

    @Test
    fun `Stub createPayment with capture=false returns WAITING_FOR_CAPTURE and expiresAt`() {
        val resp = stub.createPayment(
            CreatePaymentRequest(
                idempotencyKey = java.util.UUID.randomUUID(),
                amountKopecks = 10000,
                description = "test",
                returnUrl = "https://example.com",
                capture = false,
            )
        )
        assertEquals(ProviderPaymentStatus.WAITING_FOR_CAPTURE, resp.status)
        assertNotNull(resp.expiresAt)
        assertTrue(resp.expiresAt!!.isAfter(Instant.now().plus(6, ChronoUnit.DAYS)))
    }

    @Test
    fun `Stub capturePayment returns SUCCEEDED`() {
        val result = stub.capturePayment("ext-1")
        assertEquals(ProviderPaymentStatus.SUCCEEDED, result.status)
        assertEquals("ext-1", result.externalId)
    }

    @Test
    fun `Stub capturePayment with partial amount returns SUCCEEDED`() {
        val result = stub.capturePayment("ext-1", 5000)
        assertEquals(ProviderPaymentStatus.SUCCEEDED, result.status)
    }

    @Test
    fun `Stub cancelPayment returns CANCELED`() {
        val result = stub.cancelPayment("ext-1")
        assertEquals(ProviderPaymentStatus.CANCELED, result.status)
        assertEquals("ext-1", result.externalId)
    }

    // --- Payment entity new fields ---

    @Test
    fun `Payment captureMode defaults to null`() {
        val payment = Payment(
            booking = stubBooking(),
            amountKopecks = 10000,
        )
        assertNull(payment.captureMode)
    }

    @Test
    fun `Payment captureMode can be set`() {
        val payment = Payment(
            booking = stubBooking(),
            amountKopecks = 10000,
            captureMode = CaptureMode.TWO_STAGE,
        )
        assertEquals(CaptureMode.TWO_STAGE, payment.captureMode)
    }

    @Test
    fun `Payment depositAmountKopecks defaults to null`() {
        val payment = Payment(
            booking = stubBooking(),
            amountKopecks = 10000,
        )
        assertNull(payment.depositAmountKopecks)
    }

    @Test
    fun `Payment holdExpiresAt defaults to null`() {
        val payment = Payment(
            booking = stubBooking(),
            amountKopecks = 10000,
        )
        assertNull(payment.holdExpiresAt)
    }

    @Test
    fun `Payment holdExpiresAt can be set`() {
        val exp = Instant.now().plus(7, ChronoUnit.DAYS)
        val payment = Payment(
            booking = stubBooking(),
            amountKopecks = 10000,
            holdExpiresAt = exp,
        )
        assertEquals(exp, payment.holdExpiresAt)
    }

    // --- Booking entity new fields ---

    @Test
    fun `Booking paymentMode defaults to DEPOSIT_PLUS_CASH`() {
        val booking = stubBooking()
        assertEquals(PaymentMode.DEPOSIT_PLUS_CASH, booking.paymentMode)
    }

    @Test
    fun `Booking paymentMode can be set to FULL_CARD`() {
        val booking = stubBooking(paymentMode = PaymentMode.FULL_CARD)
        assertEquals(PaymentMode.FULL_CARD, booking.paymentMode)
    }

    @Test
    fun `Booking servicePriceSnapshotKopecks is set from constructor`() {
        val booking = stubBooking()
        assertEquals(200000, booking.servicePriceSnapshotKopecks)
    }

    @Test
    fun `Booking depositPercentSnapshot is set from constructor`() {
        val booking = stubBooking()
        assertEquals(20, booking.depositPercentSnapshot)
    }

    @Test
    fun `Booking scheduler fields default to null`() {
        val booking = stubBooking()
        assertNull(booking.arrivedReminderSentAt)
        assertNull(booking.completeReminderSentAt)
        assertNull(booking.autoCompletedAt)
    }

    // --- PaymentFlowProperties ---

    @Test
    fun `PaymentFlowProperties defaults`() {
        val props = PaymentFlowProperties()
        assertFalse(props.fullCardEnabled)
        assertEquals(20, props.depositPercent)
    }

    @Test
    fun `PaymentFlowProperties with full card enabled`() {
        val props = PaymentFlowProperties(fullCardEnabled = true, depositPercent = 25)
        assertTrue(props.fullCardEnabled)
        assertEquals(25, props.depositPercent)
    }

    // --- Helper ---

    private fun stubBooking(
        paymentMode: PaymentMode = PaymentMode.DEPOSIT_PLUS_CASH,
    ): Booking {
        val user = com.qleex.testUser(role = com.qleex.users.enums.Role.CLIENT)
        val masterUser = com.qleex.testUser(role = com.qleex.users.enums.Role.MASTER)
        val profile = com.qleex.masters.entity.MasterProfile(user = masterUser, displayName = "M", city = "Moscow")
        val service = com.qleex.masters.entity.MasterService(master = profile, name = "Cut", priceKopecks = 200000, durationMinutes = 60)
        return Booking(
            client = user,
            master = profile,
            service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            paymentMode = paymentMode,
            servicePriceSnapshotKopecks = 200000,
            depositPercentSnapshot = 20,
        )
    }
}
