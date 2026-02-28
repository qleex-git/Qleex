package com.qlee.payments.repository

import com.qlee.payments.entity.Refund
import org.springframework.data.jpa.repository.Query
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.repository.query.Param
import java.util.UUID

interface RefundRepository : JpaRepository<Refund, UUID> {
    fun findByPaymentId(paymentId: UUID): List<Refund>

    @Query("SELECT COALESCE(SUM(r.amountKopecks), 0) FROM Refund r WHERE r.payment.id = :paymentId")
    fun sumAmountKopecksByPaymentId(@Param("paymentId") paymentId: UUID): Long
}
