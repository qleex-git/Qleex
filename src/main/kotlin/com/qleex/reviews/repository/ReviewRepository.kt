package com.qleex.reviews.repository

import com.qleex.reviews.entity.Review
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface ReviewRepository : JpaRepository<Review, UUID> {

    fun findAllByClientIdOrderByCreatedAtDesc(clientId: UUID): List<Review>

    fun findAllByMasterIdOrderByCreatedAtDesc(masterId: UUID): List<Review>

    fun findByBookingId(bookingId: UUID): Review?

    fun existsByBookingId(bookingId: UUID): Boolean

    @Query("SELECT AVG(r.rating) FROM Review r WHERE r.master.id = :masterId")
    fun averageRatingByMasterId(@Param("masterId") masterId: UUID): Double?

    fun countByMasterId(masterId: UUID): Long

    @Query("SELECT r.booking.id FROM Review r WHERE r.booking.id IN :bookingIds")
    fun findBookingIdsWithReview(@Param("bookingIds") bookingIds: List<UUID>): Set<UUID>

    @Query("""
        SELECT r FROM Review r
        WHERE r.master.id = :masterId
        ORDER BY CASE WHEN r.masterReply IS NULL THEN 0 ELSE 1 END, r.createdAt DESC
    """)
    fun findAllByMasterIdUnrepliedFirst(
        @Param("masterId") masterId: UUID,
        pageable: Pageable,
    ): Page<Review>
}
