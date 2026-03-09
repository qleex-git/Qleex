package com.qleex.reviews.repository

import com.qleex.reviews.entity.Review
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface ReviewRepository : JpaRepository<Review, UUID> {

    fun findAllByMasterIdOrderByCreatedAtDesc(masterId: UUID): List<Review>

    fun findByBookingId(bookingId: UUID): Review?

    fun existsByBookingId(bookingId: UUID): Boolean

    @Query("SELECT AVG(r.rating) FROM Review r WHERE r.master.id = :masterId")
    fun averageRatingByMasterId(@Param("masterId") masterId: UUID): Double?

    fun countByMasterId(masterId: UUID): Long

    @Query("SELECT r.booking.id FROM Review r WHERE r.booking.id IN :bookingIds")
    fun findBookingIdsWithReview(@Param("bookingIds") bookingIds: List<UUID>): Set<UUID>
}
