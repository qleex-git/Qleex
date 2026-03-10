package com.qleex.payments.repository

import com.qleex.payments.entity.PaymentReconfirmationIntent
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface PaymentReconfirmationIntentRepository : JpaRepository<PaymentReconfirmationIntent, UUID> {

    @Query(
        "SELECT i FROM PaymentReconfirmationIntent i WHERE i.payment.id = :paymentId AND i.status = 'PENDING'"
    )
    fun findPendingByPaymentId(paymentId: UUID): PaymentReconfirmationIntent?

    @Query(
        "SELECT i FROM PaymentReconfirmationIntent i WHERE i.booking.id = :bookingId AND i.status = 'PENDING'"
    )
    fun findPendingByBookingId(bookingId: UUID): PaymentReconfirmationIntent?

    @Query(
        "SELECT i FROM PaymentReconfirmationIntent i WHERE i.status = 'PENDING' AND i.expiresAt < :now"
    )
    fun findExpiredPendingIntents(now: Instant): List<PaymentReconfirmationIntent>
}
