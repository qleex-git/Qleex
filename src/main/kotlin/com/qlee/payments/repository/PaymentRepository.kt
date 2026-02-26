package com.qlee.payments.repository

import com.qlee.payments.entity.Payment
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface PaymentRepository : JpaRepository<Payment, UUID> {
    fun findByBookingId(bookingId: UUID): Payment?
}
