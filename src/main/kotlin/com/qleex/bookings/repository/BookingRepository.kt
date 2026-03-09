package com.qleex.bookings.repository

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.CancelledBy
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.Optional
import java.util.UUID

interface BookingRepository : JpaRepository<Booking, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Booking b WHERE b.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): Optional<Booking>

    fun findAllByClientIdOrderByStartsAtDesc(clientId: UUID): List<Booking>

    fun findAllByMasterIdOrderByStartsAtDesc(masterId: UUID): List<Booking>

    @Query("""
        SELECT b FROM Booking b
        WHERE b.master.id = :masterId
          AND b.startsAt >= :dayStart
          AND b.startsAt < :dayEnd
          AND b.status <> :cancelledStatus
        ORDER BY b.startsAt
    """)
    fun findNonCancelledForMasterOnDay(
        @Param("masterId") masterId: UUID,
        @Param("dayStart") dayStart: Instant,
        @Param("dayEnd") dayEnd: Instant,
        @Param("cancelledStatus") cancelledStatus: BookingStatus,
    ): List<Booking>

    @Query("""
        SELECT b FROM Booking b
        WHERE b.status IN :statuses
          AND b.reminder24hSentAt IS NULL
          AND b.startsAt > :windowStart
          AND b.startsAt <= :windowEnd
    """)
    fun findNeedingReminder24h(
        @Param("windowStart") windowStart: Instant,
        @Param("windowEnd") windowEnd: Instant,
        @Param("statuses") statuses: List<BookingStatus>,
    ): List<Booking>

    @Query("""
        SELECT b FROM Booking b
        WHERE b.status IN :statuses
          AND b.reminder1hSentAt IS NULL
          AND b.startsAt > :windowStart
          AND b.startsAt <= :windowEnd
    """)
    fun findNeedingReminder1h(
        @Param("windowStart") windowStart: Instant,
        @Param("windowEnd") windowEnd: Instant,
        @Param("statuses") statuses: List<BookingStatus>,
    ): List<Booking>

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.client.id = :clientId AND b.cancelledBy = 'CLIENT' AND b.isLateCancellation = true AND b.updatedAt > :since")
    fun countLateCancellationsByClientSince(@Param("clientId") clientId: UUID, @Param("since") since: Instant): Long

    @Query("SELECT b FROM Booking b WHERE b.status = :status AND b.endsAt < :cutoff")
    fun findByStatusAndEndsAtBefore(@Param("status") status: BookingStatus, @Param("cutoff") cutoff: Instant): List<Booking>

    fun countByStatus(status: BookingStatus): Long

    fun existsByClientIdAndStatusIn(clientId: UUID, statuses: Collection<BookingStatus>): Boolean
    fun existsByMasterIdAndStatusIn(masterId: UUID, statuses: Collection<BookingStatus>): Boolean

    fun countByMasterId(masterId: UUID): Long

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.master.id = :masterId AND b.status = :status")
    fun countByMasterIdAndStatus(@Param("masterId") masterId: UUID, @Param("status") status: BookingStatus): Long

    @Query("SELECT COUNT(b) FROM Booking b WHERE b.master.id = :masterId AND b.status = 'CANCELLED' AND b.cancelledBy = :cancelledBy")
    fun countByMasterIdAndCancelledBy(@Param("masterId") masterId: UUID, @Param("cancelledBy") cancelledBy: CancelledBy): Long
}
