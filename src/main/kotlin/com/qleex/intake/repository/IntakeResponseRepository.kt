package com.qleex.intake.repository

import com.qleex.intake.entity.IntakeResponse
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface IntakeResponseRepository : JpaRepository<IntakeResponse, UUID> {
    fun findByBookingId(bookingId: UUID): IntakeResponse?
    fun existsByBookingId(bookingId: UUID): Boolean

    @Query("SELECT ir.booking.id FROM IntakeResponse ir WHERE ir.booking.id IN :bookingIds")
    fun findBookingIdsWithResponse(@Param("bookingIds") bookingIds: Collection<UUID>): Set<UUID>
}
