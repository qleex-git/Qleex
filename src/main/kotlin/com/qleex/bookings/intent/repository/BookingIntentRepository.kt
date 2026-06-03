package com.qleex.bookings.intent.repository

import com.qleex.bookings.intent.entity.BookingIntent
import com.qleex.bookings.intent.enums.BookingIntentStatus
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface BookingIntentRepository : JpaRepository<BookingIntent, UUID> {

    @Query("""
        SELECT i FROM BookingIntent i
        WHERE i.client.id = :clientId AND i.master.id = :masterId
          AND i.service.id = :serviceId AND i.desiredStart = :desiredStart
          AND i.status IN :openStatuses
    """)
    fun findOpenByClientAndChoice(
        @Param("clientId") clientId: UUID,
        @Param("masterId") masterId: UUID,
        @Param("serviceId") serviceId: UUID,
        @Param("desiredStart") desiredStart: Instant,
        @Param("openStatuses") openStatuses: List<BookingIntentStatus>,
    ): BookingIntent?

    @Query("""
        SELECT i FROM BookingIntent i
        WHERE i.status = :status AND i.createdAt < :cutoff
        ORDER BY i.createdAt ASC
    """)
    fun findByStatusAndCreatedAtBefore(
        @Param("status") status: BookingIntentStatus,
        @Param("cutoff") cutoff: Instant,
        pageable: Pageable,
    ): List<BookingIntent>

    @Query("""
        SELECT i FROM BookingIntent i
        WHERE i.status IN :statuses AND i.createdAt < :cutoff
        ORDER BY i.createdAt ASC
    """)
    fun findStaleOpen(
        @Param("statuses") statuses: List<BookingIntentStatus>,
        @Param("cutoff") cutoff: Instant,
        pageable: org.springframework.data.domain.Pageable,
    ): List<BookingIntent>

    @Query("""
        SELECT i FROM BookingIntent i
        WHERE i.client.id = :clientId AND i.master.id = :masterId
          AND i.service.id = :serviceId AND i.desiredStart = :desiredStart
          AND i.status IN :openStatuses
    """)
    fun findForConversion(
        @Param("clientId") clientId: UUID,
        @Param("masterId") masterId: UUID,
        @Param("serviceId") serviceId: UUID,
        @Param("desiredStart") desiredStart: Instant,
        @Param("openStatuses") openStatuses: List<BookingIntentStatus>,
    ): BookingIntent?
}
