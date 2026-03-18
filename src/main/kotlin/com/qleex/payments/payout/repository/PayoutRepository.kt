package com.qleex.payments.payout.repository

import com.qleex.payments.payout.entity.Payout
import com.qleex.payments.payout.enums.PayoutStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface PayoutRepository : JpaRepository<Payout, UUID> {

    fun findAllByMasterIdOrderByCreatedAtDesc(masterId: UUID): List<Payout>

    fun findByPaymentId(paymentId: UUID): Payout?

    fun findByMasterId(masterId: UUID, pageable: Pageable): Page<Payout>

    fun findByStatus(status: PayoutStatus): List<Payout>

    @Query(
        "SELECT p FROM Payout p WHERE p.status = :status AND p.availableAt <= :now",
    )
    fun findEligible(
        @Param("status") status: PayoutStatus,
        @Param("now") now: Instant,
        pageable: Pageable,
    ): List<Payout>

    @Query(
        "SELECT p FROM Payout p WHERE p.status = com.qleex.payments.payout.enums.PayoutStatus.PROCESSING",
    )
    fun findProcessing(): List<Payout>

    @Query(
        """SELECT COALESCE(SUM(p.netAmountKopecks), 0) FROM Payout p
           WHERE p.master.id = :masterId AND p.status = :status""",
    )
    fun sumNetAmountByMasterAndStatus(
        @Param("masterId") masterId: UUID,
        @Param("status") status: PayoutStatus,
    ): Long

    @Query(
        """SELECT p FROM Payout p WHERE p.master.id = :masterId
           AND p.status = com.qleex.payments.payout.enums.PayoutStatus.SUCCEEDED
           ORDER BY p.processedAt DESC""",
    )
    fun findLastSucceeded(@Param("masterId") masterId: UUID, pageable: Pageable): List<Payout>

    @Query(
        """SELECT p FROM Payout p
           WHERE (:status IS NULL OR p.status = :status)
           AND (:masterId IS NULL OR p.master.id = :masterId)
           AND (:from IS NULL OR p.createdAt >= :from)
           AND (:to IS NULL OR p.createdAt < :to)""",
    )
    fun findFiltered(
        @Param("status") status: PayoutStatus?,
        @Param("masterId") masterId: UUID?,
        @Param("from") from: Instant?,
        @Param("to") to: Instant?,
        pageable: Pageable,
    ): Page<Payout>

    @Query(
        """SELECT p FROM Payout p
           WHERE (:masterId IS NULL OR p.master.id = :masterId)
           AND (:bookingId IS NULL OR p.payment.booking.id = :bookingId)""",
    )
    fun findForSupport(
        @Param("masterId") masterId: UUID?,
        @Param("bookingId") bookingId: UUID?,
        pageable: Pageable,
    ): Page<Payout>

    @Query("SELECT COUNT(p) FROM Payout p WHERE p.status = :status")
    fun countByStatus(@Param("status") status: PayoutStatus): Long

    @Query(
        """SELECT COALESCE(SUM(p.netAmountKopecks), 0) FROM Payout p
           WHERE p.status = com.qleex.payments.payout.enums.PayoutStatus.SUCCEEDED""",
    )
    fun sumTotalPaidOut(): Long
}
