package com.qleex.payments.repository

import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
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

    @Query("SELECT p FROM Payment p WHERE p.status = com.qleex.payments.enums.PaymentStatus.AUTHORIZED AND p.holdExpiresAt IS NOT NULL AND p.holdExpiresAt < :before")
    fun findAuthorizedExpiringBefore(@Param("before") before: Instant): List<Payment>

    fun findByExternalId(externalId: String): Payment?

    fun findByIdempotencyKey(idempotencyKey: UUID?): Payment?

    @Query("SELECT p FROM Payment p WHERE p.booking.master.id = :masterId AND p.status = :status AND p.updatedAt >= :from AND p.updatedAt < :to")
    fun findByMasterIdAndStatusAndPeriod(masterId: UUID, status: PaymentStatus, from: Instant, to: Instant): List<Payment>

    @Query("SELECT p FROM Payment p WHERE p.status = com.qleex.payments.enums.PaymentStatus.PENDING AND p.externalId IS NOT NULL AND p.createdAt < :threshold")
    fun findPendingOlderThan(@Param("threshold") threshold: Instant): List<Payment>

    @Query("SELECT p FROM Payment p WHERE p.status = com.qleex.payments.enums.PaymentStatus.CREATING AND p.createdAt < :threshold")
    fun findCreatingOlderThan(@Param("threshold") threshold: Instant): List<Payment>

    @Query("SELECT p FROM Payment p WHERE p.booking.id IN :bookingIds")
    fun findByBookingIdIn(@Param("bookingIds") bookingIds: List<UUID>): List<Payment>

    @Query("SELECT p FROM Payment p WHERE p.booking.id IN :bookingIds AND p.role = :role")
    fun findByBookingIdInAndRole(@Param("bookingIds") bookingIds: List<UUID>, @Param("role") role: PaymentRole): List<Payment>

    @Query("SELECT p.booking.id FROM Payment p WHERE p.booking.id IN :bookingIds AND p.role = com.qleex.payments.enums.PaymentRole.TIP AND p.status = com.qleex.payments.enums.PaymentStatus.CAPTURED")
    fun findBookingIdsWithCapturedTip(@Param("bookingIds") bookingIds: List<UUID>): Set<UUID>

    @Query(
        """SELECT p FROM Payment p
           WHERE p.status = com.qleex.payments.enums.PaymentStatus.CAPTURED
           AND p.role = com.qleex.payments.enums.PaymentRole.DEPOSIT
           AND p.capturedAt IS NOT NULL
           AND p.capturedAt <= :threshold
           AND p.booking.status = com.qleex.bookings.enums.BookingStatus.COMPLETED
           AND NOT EXISTS (SELECT 1 FROM com.qleex.payments.payout.entity.Payout po WHERE po.payment.id = p.id)""",
    )
    fun findCapturedDepositsWithoutPayout(@Param("threshold") threshold: Instant): List<Payment>
}
