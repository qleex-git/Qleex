package com.qleex.reviews.repository

import com.qleex.reviews.entity.Review
import com.qleex.reviews.enums.ReviewModerationStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface ReviewStatsProjection {
    fun getRating(): Int
    fun getCount(): Long
}

interface MasterAvgRatingProjection {
    fun getMasterId(): UUID
    fun getAvgRating(): Double?
}

interface MasterReviewCountProjection {
    fun getMasterId(): UUID
    fun getCount(): Long
}

/**
 * Per-salon-master rating aggregate. Salon team members ([com.qleex.salons.entity.SalonMaster])
 * are NOT platform [com.qleex.masters.entity.MasterProfile] rows and carry no denormalised
 * rating, so their trust signal is derived from reviews joined to bookings on
 * `salon_master_id` (same join as [com.qleex.salons.SalonAnalyticsQueries]).
 */
interface SalonMasterRatingProjection {
    fun getSalonMasterId(): UUID
    fun getAvgRating(): Double?
    fun getReviewCount(): Long
}

interface ReviewRepository : JpaRepository<Review, UUID> {

    fun findAllByClientIdOrderByCreatedAtDesc(clientId: UUID): List<Review>

    fun findAllByMasterIdOrderByCreatedAtDesc(masterId: UUID): List<Review>

    fun findByBookingId(bookingId: UUID): Review?

    fun existsByBookingId(bookingId: UUID): Boolean

    @Query("SELECT AVG(r.rating) FROM Review r WHERE r.master.id = :masterId AND r.moderationStatus = 'APPROVED'")
    fun averageRatingByMasterId(@Param("masterId") masterId: UUID): Double?

    @Query(
        value = "SELECT master_id AS masterId, AVG(rating) AS avgRating FROM reviews WHERE master_id IN :masterIds AND moderation_status = 'APPROVED' GROUP BY master_id",
        nativeQuery = true,
    )
    fun averageRatingsByMasterIdIn(@Param("masterIds") masterIds: Collection<UUID>): List<MasterAvgRatingProjection>

    @Query("SELECT COUNT(r) FROM Review r WHERE r.master.id = :masterId AND r.moderationStatus = 'APPROVED'")
    fun countApprovedByMasterId(@Param("masterId") masterId: UUID): Long

    @Query("SELECT COUNT(r) FROM Review r WHERE r.master.id = :masterId AND r.moderationStatus = 'APPROVED' AND r.createdAt >= :since")
    fun countApprovedByMasterIdSince(@Param("masterId") masterId: UUID, @Param("since") since: java.time.Instant): Long

    fun countByMasterId(masterId: UUID): Long

    /**
     * Count reviews in PENDING_REVIEW state — used by
     * [com.qleex.admin.ModerationDigestScheduler] for the daily digest.
     * Previously a `0L` stub; the count method just had no caller until
     * the scheduler was wired up to real counts on 2026-05-24.
     */
    fun countByModerationStatus(status: com.qleex.reviews.enums.ReviewModerationStatus): Long

    @Query(
        value = "SELECT master_id AS masterId, COUNT(*) AS count FROM reviews WHERE master_id IN :masterIds AND moderation_status = 'APPROVED' GROUP BY master_id",
        nativeQuery = true,
    )
    fun countsByMasterIdIn(@Param("masterIds") masterIds: Collection<UUID>): List<MasterReviewCountProjection>

    /**
     * Batch rating aggregate for salon team members, keyed on `bookings.salon_master_id`.
     * One row per salon master that has at least one APPROVED review; masters with none
     * are simply absent (caller defaults them to null rating / 0 count). Single query for
     * the whole list — no per-master N+1.
     */
    @Query(
        value = """
            SELECT b.salon_master_id AS salonMasterId,
                   AVG(r.rating) AS avgRating,
                   COUNT(r.id) AS reviewCount
            FROM reviews r
            JOIN bookings b ON r.booking_id = b.id
            WHERE b.salon_master_id IN :salonMasterIds
              AND r.moderation_status = 'APPROVED'
            GROUP BY b.salon_master_id
        """,
        nativeQuery = true,
    )
    fun ratingsBySalonMasterIdIn(
        @Param("salonMasterIds") salonMasterIds: Collection<UUID>,
    ): List<SalonMasterRatingProjection>

    @Query("SELECT r.booking.id FROM Review r WHERE r.booking.id IN :bookingIds")
    fun findBookingIdsWithReview(@Param("bookingIds") bookingIds: List<UUID>): Set<UUID>

    @Query("SELECT r FROM Review r WHERE r.booking.id IN :bookingIds")
    fun findAllByBookingIdIn(@Param("bookingIds") bookingIds: Collection<UUID>): List<Review>

    @Query("""
        SELECT r FROM Review r
        WHERE r.master.id = :masterId
        ORDER BY CASE WHEN r.masterReply IS NULL THEN 0 ELSE 1 END, r.createdAt DESC
    """)
    fun findAllByMasterIdUnrepliedFirst(
        @Param("masterId") masterId: UUID,
        pageable: Pageable,
    ): Page<Review>

    // --- Paginated public reviews (APPROVED only) ---

    @Query("""
        SELECT r FROM Review r
        WHERE r.master.id = :masterId
          AND r.moderationStatus = 'APPROVED'
          AND (:minRating IS NULL OR r.rating >= :minRating)
          AND (:withTextOnly = false OR (r.text IS NOT NULL AND TRIM(r.text) <> ''))
        ORDER BY r.createdAt DESC, r.id DESC
    """)
    fun findPublicReviewsNewest(
        @Param("masterId") masterId: UUID,
        @Param("minRating") minRating: Int?,
        @Param("withTextOnly") withTextOnly: Boolean,
        pageable: Pageable,
    ): Page<Review>

    @Query("""
        SELECT r FROM Review r
        WHERE r.master.id = :masterId
          AND r.moderationStatus = 'APPROVED'
          AND (:minRating IS NULL OR r.rating >= :minRating)
          AND (:withTextOnly = false OR (r.text IS NOT NULL AND TRIM(r.text) <> ''))
        ORDER BY r.createdAt ASC, r.id ASC
    """)
    fun findPublicReviewsOldest(
        @Param("masterId") masterId: UUID,
        @Param("minRating") minRating: Int?,
        @Param("withTextOnly") withTextOnly: Boolean,
        pageable: Pageable,
    ): Page<Review>

    @Query("""
        SELECT r FROM Review r
        WHERE r.master.id = :masterId
          AND r.moderationStatus = 'APPROVED'
          AND (:minRating IS NULL OR r.rating >= :minRating)
          AND (:withTextOnly = false OR (r.text IS NOT NULL AND TRIM(r.text) <> ''))
        ORDER BY r.rating DESC, r.createdAt DESC, r.id DESC
    """)
    fun findPublicReviewsHighest(
        @Param("masterId") masterId: UUID,
        @Param("minRating") minRating: Int?,
        @Param("withTextOnly") withTextOnly: Boolean,
        pageable: Pageable,
    ): Page<Review>

    @Query("""
        SELECT r FROM Review r
        WHERE r.master.id = :masterId
          AND r.moderationStatus = 'APPROVED'
          AND (:minRating IS NULL OR r.rating >= :minRating)
          AND (:withTextOnly = false OR (r.text IS NOT NULL AND TRIM(r.text) <> ''))
        ORDER BY r.rating ASC, r.createdAt DESC, r.id DESC
    """)
    fun findPublicReviewsLowest(
        @Param("masterId") masterId: UUID,
        @Param("minRating") minRating: Int?,
        @Param("withTextOnly") withTextOnly: Boolean,
        pageable: Pageable,
    ): Page<Review>

    // --- Stats (APPROVED only) ---

    @Query("""
        SELECT r.rating AS rating, COUNT(r) AS count
        FROM Review r
        WHERE r.master.id = :masterId AND r.moderationStatus = 'APPROVED'
        GROUP BY r.rating
        ORDER BY r.rating
    """)
    fun ratingDistribution(@Param("masterId") masterId: UUID): List<ReviewStatsProjection>

    @Query("SELECT COUNT(r) FROM Review r WHERE r.master.id = :masterId AND r.moderationStatus = 'APPROVED' AND r.masterReply IS NOT NULL")
    fun countApprovedWithReply(@Param("masterId") masterId: UUID): Long

    @Query("SELECT COUNT(r) FROM Review r WHERE r.master.id = :masterId AND r.moderationStatus = 'APPROVED' AND r.text IS NOT NULL AND TRIM(r.text) <> ''")
    fun countApprovedWithText(@Param("masterId") masterId: UUID): Long

    // --- Salon aggregate ---

    @Query("""
        SELECT r FROM Review r
        WHERE r.booking.salonMaster.salon.id = :salonId
          AND r.moderationStatus = 'APPROVED'
        ORDER BY r.createdAt DESC, r.id DESC
    """)
    fun findApprovedBySalonId(@Param("salonId") salonId: UUID, pageable: Pageable): Page<Review>

    @Query("SELECT AVG(r.rating) FROM Review r WHERE r.booking.salonMaster.salon.id = :salonId AND r.moderationStatus = 'APPROVED'")
    fun averageRatingBySalonId(@Param("salonId") salonId: UUID): Double?

    @Query("SELECT COUNT(r) FROM Review r WHERE r.booking.salonMaster.salon.id = :salonId AND r.moderationStatus = 'APPROVED'")
    fun countApprovedBySalonId(@Param("salonId") salonId: UUID): Long

    // --- Admin ---

    fun findByModerationStatus(status: ReviewModerationStatus, pageable: Pageable): Page<Review>

    // --- Public platform-wide showcase (marketing /reviews page) ---

    /**
     * Recent high-rated APPROVED reviews with text, across all masters. JOIN FETCH the ToOne
     * associations the showcase DTO reads (client/master/service) to avoid N+1 + LazyInit. Photos
     * load separately. ToOne-only fetch → pagination stays DB-side (no in-memory-paging warning).
     */
    @Query(
        """
        SELECT r FROM Review r
        JOIN FETCH r.client
        JOIN FETCH r.master
        JOIN FETCH r.booking b
        JOIN FETCH b.service
        WHERE r.moderationStatus = 'APPROVED'
          AND r.text IS NOT NULL AND TRIM(r.text) <> ''
          AND r.rating >= 4
        ORDER BY r.createdAt DESC
        """,
    )
    fun findApprovedShowcase(pageable: Pageable): List<Review>

    @Query("SELECT COUNT(r) FROM Review r WHERE r.moderationStatus = 'APPROVED'")
    fun countApprovedShowcase(): Long

    @Query("SELECT AVG(r.rating) FROM Review r WHERE r.moderationStatus = 'APPROVED'")
    fun averageApprovedRating(): Double?

    @Query("SELECT COUNT(DISTINCT r.master.id) FROM Review r WHERE r.moderationStatus = 'APPROVED'")
    fun countDistinctMastersWithApproved(): Long
}
