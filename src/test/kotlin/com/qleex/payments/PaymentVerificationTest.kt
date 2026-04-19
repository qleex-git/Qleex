package com.qleex.payments

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.provider.ProviderPaymentDetails
import com.qleex.payments.provider.ProviderPaymentStatus
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class PaymentVerificationTest {

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun makePayment(amountKopecks: Long = 20000L): Payment {
        val masterUser = testUser(id = UUID.randomUUID(), role = Role.MASTER)
        val clientUser = testUser(id = UUID.randomUUID(), role = Role.CLIENT)
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow").also {
            setId(it, UUID.randomUUID())
        }
        val service = MasterService(master = profile, name = "Haircut", priceKopecks = 100000, durationMinutes = 60).also {
            setId(it, UUID.randomUUID())
        }
        val booking = Booking(
            client = clientUser, master = profile, service = service,
            startsAt = Instant.parse("2025-06-01T10:00:00Z"),
            endsAt = Instant.parse("2025-06-01T11:00:00Z"),
            status = BookingStatus.CONFIRMED,
        ).also { setId(it, bookingId) }

        return Payment(
            booking = booking, amountKopecks = amountKopecks, status = PaymentStatus.PENDING, externalId = "ext-123",
        ).also { setId(it, UUID.randomUUID()) }
    }

    private fun details(
        amountKopecks: Long = 20000L,
        currency: String = "RUB",
        bookingIdStr: String? = null,
        recipientAccountId: String? = null,
    ) = ProviderPaymentDetails(
        status = ProviderPaymentStatus.SUCCEEDED,
        amountKopecks = amountKopecks,
        currency = currency,
        metadata = if (bookingIdStr != null) mapOf("booking_id" to bookingIdStr) else emptyMap(),
        recipientAccountId = recipientAccountId,
    )

    @Test
    fun `verify passes for valid details`() {
        val result = PaymentVerification.verify(details(20000, bookingIdStr = bookingId.toString()), makePayment(), "shop-123")
        assertTrue(result.ok)
        assertNull(result.reason)
    }

    @Test
    fun `verify fails on amount mismatch`() {
        val result = PaymentVerification.verify(details(15000), makePayment(20000), "")
        assertFalse(result.ok)
        assertEquals(PaymentMismatchReason.AMOUNT_MISMATCH, result.reason)
    }

    @Test
    fun `verify passes when STUB amount is 0`() {
        val result = PaymentVerification.verify(details(amountKopecks = 0), makePayment(20000), "")
        assertTrue(result.ok)
    }

    @Test
    fun `verify fails on unexpected currency`() {
        val result = PaymentVerification.verify(details(currency = "USD"), makePayment(), "")
        assertFalse(result.ok)
        assertEquals(PaymentMismatchReason.UNEXPECTED_CURRENCY, result.reason)
    }

    @Test
    fun `verify fails on booking_id mismatch`() {
        val result = PaymentVerification.verify(
            details(bookingIdStr = "00000000-0000-0000-0000-000000000099"), makePayment(), "",
        )
        assertFalse(result.ok)
        assertEquals(PaymentMismatchReason.BOOKING_ID_MISMATCH, result.reason)
    }

    @Test
    fun `verify fails on recipient mismatch`() {
        val result = PaymentVerification.verify(
            details(recipientAccountId = "shop-WRONG"), makePayment(), "shop-123",
        )
        assertFalse(result.ok)
        assertEquals(PaymentMismatchReason.RECIPIENT_MISMATCH, result.reason)
    }

    @Test
    fun `verify passes with all sentinel skips`() {
        val result = PaymentVerification.verify(
            details(amountKopecks = 0, currency = "RUB", bookingIdStr = null, recipientAccountId = null),
            makePayment(), "",
        )
        assertTrue(result.ok)
    }
}
