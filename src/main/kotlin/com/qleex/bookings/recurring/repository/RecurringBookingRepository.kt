package com.qleex.bookings.recurring.repository

import com.qleex.bookings.recurring.entity.RecurringBooking
import com.qleex.bookings.recurring.enums.RecurringBookingStatus
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDate
import java.util.UUID

interface RecurringBookingRepository : JpaRepository<RecurringBooking, UUID> {

    fun findAllByClientIdOrderByCreatedAtDesc(clientId: UUID): List<RecurringBooking>

    fun countByClientIdAndStatus(clientId: UUID, status: RecurringBookingStatus): Long

    @Query("SELECT r FROM RecurringBooking r WHERE r.master.id = :masterId AND r.status = 'ACTIVE'")
    fun findActiveByMasterId(@Param("masterId") masterId: UUID): List<RecurringBooking>

    @Query("SELECT r FROM RecurringBooking r WHERE r.service.id = :serviceId AND r.status = 'ACTIVE'")
    fun findActiveByServiceId(@Param("serviceId") serviceId: UUID): List<RecurringBooking>

    @Query("""
        SELECT r FROM RecurringBooking r
        WHERE r.status = 'ACTIVE'
          AND r.nextOccurrenceDate <= :horizon
        ORDER BY r.nextOccurrenceDate ASC
    """)
    fun findActiveReadyToGenerate(
        @Param("horizon") horizon: LocalDate,
        pageable: Pageable,
    ): List<RecurringBooking>
}
