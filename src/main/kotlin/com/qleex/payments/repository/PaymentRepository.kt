package com.qleex.payments.repository

import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentRole
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.sql.Date
import java.time.Instant
import java.util.UUID

interface PaymentRepository : JpaRepository<Payment, UUID> {
    fun findByBookingId(bookingId: UUID): Payment?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.booking.id = :bookingId")
    fun findByBookingIdForUpdate(@Param("bookingId") bookingId: UUID): Payment?

    fun findByBookingIdAndRole(bookingId: UUID, role: PaymentRole): Payment?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.booking.id = :bookingId AND p.role = :role")
    fun findByBookingIdAndRoleForUpdate(@Param("bookingId") bookingId: UUID, @Param("role") role: PaymentRole): Payment?

    // B10 — Pageable so a degrade of T-Bank doesn't pull tens of thousands
    // of stuck authorisations into one scheduler tick. Caller iterates by
    // page; remainder is picked up at the next tick. Order column required
    // for deterministic pagination.
    @Query("SELECT p FROM Payment p WHERE p.status = com.qleex.payments.enums.PaymentStatus.AUTHORIZED AND p.holdExpiresAt IS NOT NULL AND p.holdExpiresAt < :before ORDER BY p.holdExpiresAt ASC")
    fun findAuthorizedExpiringBefore(@Param("before") before: Instant, pageable: Pageable): List<Payment>

    fun findByExternalId(externalId: String): Payment?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.externalId = :externalId")
    fun findByExternalIdForUpdate(@Param("externalId") externalId: String): Payment?

    fun findByIdempotencyKey(idempotencyKey: UUID?): Payment?

    // B10 — Pageable. CSV export over a wide period (master quarterly /
    // annual revenue) can pull thousands of rows; the caller iterates pages
    // and streams CSV rows out as it goes instead of materialising the full
    // list in memory.
    @Query(
        """SELECT p FROM Payment p
           WHERE p.booking.master.id = :masterId
           AND p.role = com.qleex.payments.enums.PaymentRole.DEPOSIT
           AND p.status = com.qleex.payments.enums.PaymentStatus.CAPTURED
           AND p.updatedAt >= :from AND p.updatedAt < :to
           ORDER BY p.updatedAt ASC""",
    )
    fun findDepositsByMasterAndPeriod(masterId: UUID, from: Instant, to: Instant, pageable: Pageable): List<Payment>

    // M3 — settlement (fee + payout) totals for the earnings dashboard as a single SUM
    // aggregate. Replaces a page-of-5000 fetch-then-sum in PaymentQueryService.getEarnings
    // that silently understated fee/payout once a master accumulated >5000 captured deposits
    // in the window. COALESCE keeps it 0 (not null) on an empty window.
    @Query(
        """SELECT COALESCE(SUM(p.platformFeeKopecks), 0L) AS feeKopecks,
                  COALESCE(SUM(p.masterPayoutKopecks), 0L) AS payoutKopecks
           FROM Payment p
           WHERE p.booking.master.id = :masterId
           AND p.role = com.qleex.payments.enums.PaymentRole.DEPOSIT
           AND p.status = com.qleex.payments.enums.PaymentStatus.CAPTURED
           AND p.updatedAt >= :from AND p.updatedAt < :to""",
    )
    fun sumCapturedDepositSettlement(masterId: UUID, from: Instant, to: Instant): DepositSettlementSumProjection

    @Query(
        value = """SELECT DATE(p.updated_at AT TIME ZONE :tz) AS day,
                          SUM(COALESCE(p.captured_amount_kopecks, p.amount_kopecks)) / 100 AS total_rubles,
                          COUNT(DISTINCT p.booking_id) AS paid_bookings_count
                   FROM payments p JOIN bookings b ON p.booking_id = b.id
                   WHERE b.master_id = :masterId AND p.status = 'CAPTURED' AND p.role = 'DEPOSIT'
                     AND p.updated_at >= :from AND p.updated_at < :to
                   GROUP BY DATE(p.updated_at AT TIME ZONE :tz) ORDER BY day""",
        nativeQuery = true,
    )
    fun findDailyRevenue(masterId: UUID, from: Instant, to: Instant, tz: String): List<DailyRevenueProjection>

    // B10 — Pageable. Reconciliation scheduler — stuck PENDING payments
    // accumulate during a T-Bank outage. Process by page each tick.
    @Query("SELECT p FROM Payment p WHERE p.status = com.qleex.payments.enums.PaymentStatus.PENDING AND p.externalId IS NOT NULL AND p.createdAt < :threshold ORDER BY p.createdAt ASC")
    fun findPendingOlderThan(@Param("threshold") threshold: Instant, pageable: Pageable): List<Payment>

    // B10 — Pageable. Retry scheduler for CREATING payments stuck pre-
    // initiation.
    @Query("SELECT p FROM Payment p WHERE p.status = com.qleex.payments.enums.PaymentStatus.CREATING AND p.createdAt < :threshold ORDER BY p.createdAt ASC")
    fun findCreatingOlderThan(@Param("threshold") threshold: Instant, pageable: Pageable): List<Payment>

    @Query("SELECT p FROM Payment p WHERE p.booking.id IN :bookingIds")
    fun findByBookingIdIn(@Param("bookingIds") bookingIds: List<UUID>): List<Payment>

    @Query("SELECT p FROM Payment p WHERE p.booking.id IN :bookingIds AND p.role = :role")
    fun findByBookingIdInAndRole(@Param("bookingIds") bookingIds: List<UUID>, @Param("role") role: PaymentRole): List<Payment>

    @Query("SELECT p.booking.id FROM Payment p WHERE p.booking.id IN :bookingIds AND p.role = com.qleex.payments.enums.PaymentRole.TIP AND p.status = com.qleex.payments.enums.PaymentStatus.CAPTURED")
    fun findBookingIdsWithCapturedTip(@Param("bookingIds") bookingIds: List<UUID>): Set<UUID>

    // B10 — Pageable. Payout scheduler: completed bookings with captured
    // deposits awaiting payout. Without pagination, a payout-service
    // outage builds an unbounded backlog that swamps the next successful
    // tick.
    @Query(
        """SELECT p FROM Payment p
           WHERE p.status = com.qleex.payments.enums.PaymentStatus.CAPTURED
           AND p.role = com.qleex.payments.enums.PaymentRole.DEPOSIT
           AND p.capturedAt IS NOT NULL
           AND p.capturedAt <= :threshold
           AND p.booking.status = com.qleex.bookings.enums.BookingStatus.COMPLETED
           AND NOT EXISTS (SELECT 1 FROM com.qleex.payments.payout.entity.Payout po WHERE po.payment.id = p.id)
           ORDER BY p.capturedAt ASC""",
    )
    fun findCapturedDepositsWithoutPayout(@Param("threshold") threshold: Instant, pageable: Pageable): List<Payment>

    @Query(
        value = """SELECT p.updated_at,
                          COALESCE(string_agg(DISTINCT bs.service_name, ', ' ORDER BY bs.service_name), ms.name, 'Услуга') AS service_names,
                          u.name AS client_name,
                          COALESCE(p.captured_amount_kopecks, p.amount_kopecks) AS amount_kopecks,
                          p.platform_fee_kopecks, p.master_payout_kopecks
                   FROM payments p
                   JOIN bookings b ON p.booking_id = b.id
                   LEFT JOIN master_services ms ON b.service_id = ms.id
                   JOIN users u ON b.client_id = u.id
                   LEFT JOIN booking_services bs ON bs.booking_id = b.id
                   WHERE b.master_id = :masterId AND p.status = 'CAPTURED' AND p.role = 'DEPOSIT'
                     AND p.updated_at >= :from AND p.updated_at < :to
                   GROUP BY p.id, p.updated_at, ms.name, u.name,
                            p.captured_amount_kopecks, p.amount_kopecks, p.platform_fee_kopecks, p.master_payout_kopecks
                   ORDER BY p.updated_at""",
        nativeQuery = true,
    )
    fun findCsvExportData(masterId: UUID, from: Instant, to: Instant): List<CsvExportProjection>
}

interface DailyRevenueProjection {
    fun getDay(): Date
    fun getTotalRubles(): Long
    fun getPaidBookingsCount(): Int
}

interface DepositSettlementSumProjection {
    fun getFeeKopecks(): Long
    fun getPayoutKopecks(): Long
}

interface CsvExportProjection {
    fun getUpdatedAt(): Instant
    fun getServiceNames(): String
    fun getClientName(): String?
    fun getAmountKopecks(): Long
    fun getPlatformFeeKopecks(): Long
    fun getMasterPayoutKopecks(): Long
}
