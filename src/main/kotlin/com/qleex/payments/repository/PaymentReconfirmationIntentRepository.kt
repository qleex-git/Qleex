package com.qleex.payments.repository

import com.qleex.payments.entity.PaymentReconfirmationIntent
import org.springframework.data.domain.Pageable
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

    /**
     * F73: Pageable required to bound result set. After a prolonged outage the
     * unbounded query would load all expired intents into the JVM heap on a
     * single tick, OOM-ing the pod before draining the queue. The scheduler
     * passes a fixed page size matching its declarative `batchSize`.
     */
    @Query(
        "SELECT i FROM PaymentReconfirmationIntent i WHERE i.status = 'PENDING' AND i.expiresAt < :now ORDER BY i.expiresAt ASC"
    )
    fun findExpiredPendingIntents(now: Instant, pageable: Pageable): List<PaymentReconfirmationIntent>
}
