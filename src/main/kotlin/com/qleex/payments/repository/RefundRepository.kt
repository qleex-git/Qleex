package com.qleex.payments.repository

import com.qleex.payments.entity.Refund
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface RefundRepository : JpaRepository<Refund, UUID> {
    fun findByPaymentId(paymentId: UUID): List<Refund>

    /**
     * Counts only SUCCEEDED refunds for idempotency guard (prevent over-refund).
     * PENDING and FAILED refunds are not counted to avoid blocking legitimate retry.
     */
    @Query("SELECT COALESCE(SUM(r.amountKopecks), 0) FROM Refund r WHERE r.payment.id = :paymentId AND r.status = 'SUCCEEDED'")
    fun sumSucceededAmountKopecksByPaymentId(@Param("paymentId") paymentId: UUID): Long

    /**
     * Finds PENDING refunds with a known providerRefundId older than [threshold] for reconciliation.
     */
    @Query("SELECT r FROM Refund r WHERE r.status = 'PENDING' AND r.providerRefundId IS NOT NULL AND r.createdAt < :threshold")
    fun findPendingWithProviderIdOlderThan(@Param("threshold") threshold: Instant): List<Refund>
}
