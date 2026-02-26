package com.qlee.payments.repository

import com.qlee.payments.entity.Payment
import com.qlee.payments.enums.PaymentStatus
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface PaymentRepository : JpaRepository<Payment, UUID> {
    fun findByBookingId(bookingId: UUID): Payment?

    @Query("SELECT p FROM Payment p WHERE p.booking.master.id = :masterId AND p.status = :status AND p.updatedAt >= :from AND p.updatedAt < :to")
    fun findByMasterIdAndStatusAndPeriod(masterId: UUID, status: PaymentStatus, from: Instant, to: Instant): List<Payment>
}
