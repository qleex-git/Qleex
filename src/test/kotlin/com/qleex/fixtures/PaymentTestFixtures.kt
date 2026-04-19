package com.qleex.fixtures

import com.qleex.bookings.entity.Booking
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentStatus
import java.util.UUID

object PaymentTestFixtures {
    val DEFAULT_PAYMENT_ID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000050")

    fun payment(
        booking: Booking = BookingTestFixtures.booking(),
        amountKopecks: Long = 200_000L,
        status: PaymentStatus = PaymentStatus.PENDING,
        id: UUID = DEFAULT_PAYMENT_ID,
    ): Payment {
        val payment = Payment(booking = booking, amountKopecks = amountKopecks, status = status)
        TestIdHelper.setId(payment, id)
        return payment
    }
}
