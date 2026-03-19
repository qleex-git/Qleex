package com.qleex.masters.repository

import com.qleex.masters.entity.MasterProfile
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface MasterProfileRepository : JpaRepository<MasterProfile, UUID> {
    fun findByUserId(userId: UUID): MasterProfile?
    fun findAllByIsActiveTrue(): List<MasterProfile>
    fun findAllByIsActiveTrueAndCityIgnoreCase(city: String): List<MasterProfile>
    fun findAllByIsActiveTrueAndSalonId(salonId: UUID): List<MasterProfile>
    fun countBySalonId(salonId: UUID): Int
    fun findBySlug(slug: String): MasterProfile?
    fun existsBySlug(slug: String): Boolean
    fun findAllByUserIdIn(userIds: Collection<UUID>): List<MasterProfile>

    @Modifying
    @Query("UPDATE MasterProfile m SET m.favoritesCount = m.favoritesCount + 1 WHERE m.id = :masterId")
    fun incrementFavoritesCount(@Param("masterId") masterId: UUID): Int

    @Modifying
    @Query("UPDATE MasterProfile m SET m.favoritesCount = GREATEST(m.favoritesCount - 1, 0) WHERE m.id = :masterId")
    fun decrementFavoritesCount(@Param("masterId") masterId: UUID): Int

    @Modifying
    @Query(
        value = """
        UPDATE master_profiles mp
        SET favorites_count = (SELECT COUNT(*) FROM favorites f WHERE f.master_id = mp.id)
        """,
        nativeQuery = true,
    )
    fun reconcileFavoritesCount(): Int

    @Query(
        value = """
        SELECT
            mp.id,
            mp.display_name AS "displayName",
            mp.avatar_url AS "avatarUrl",
            mp.bio,
            mp.city,
            mp.is_featured AS "isFeatured",
            mp.salon_id AS "salonId",
            s.name AS "salonName",
            COALESCE(r.avg_rating, 0) AS "avgRating",
            COALESCE(r.review_count, 0) AS "reviewCount",
            COALESCE(b.booking_count, 0) AS "bookingCount",
            CASE WHEN sub.id IS NOT NULL THEN true ELSE false END AS "isPremium",
            mp.slug,
            mp.vacation_start AS "vacationStart",
            mp.vacation_end AS "vacationEnd",
            mp.favorites_count AS "favoritesCount"
        FROM master_profiles mp
        LEFT JOIN salons s ON s.id = mp.salon_id
        LEFT JOIN LATERAL (
            SELECT AVG(rv.rating)::DOUBLE PRECISION AS avg_rating,
                   COUNT(*)::BIGINT AS review_count
            FROM reviews rv WHERE rv.master_id = mp.id
        ) r ON true
        LEFT JOIN LATERAL (
            SELECT COUNT(*)::BIGINT AS booking_count
            FROM bookings bk
            WHERE bk.master_id = mp.id
              AND bk.status IN ('COMPLETED', 'CONFIRMED')
              AND bk.created_at > NOW() - INTERVAL '30 days'
        ) b ON true
        LEFT JOIN LATERAL (
            SELECT sub2.id
            FROM subscriptions sub2
            WHERE sub2.master_id = mp.id
              AND sub2.status = 'ACTIVE'
              AND sub2.plan = 'PREMIUM'
              AND (sub2.ends_at IS NULL OR sub2.ends_at > NOW())
            LIMIT 1
        ) sub ON true
        WHERE mp.is_active = true
          AND (:city IS NULL OR LOWER(mp.city) = LOWER(CAST(:city AS TEXT)))
          AND (CAST(:salonId AS UUID) IS NULL OR mp.salon_id = CAST(:salonId AS UUID))
          AND (
              :query IS NULL
              OR mp.display_name ILIKE '%' || CAST(:query AS TEXT) || '%'
              OR EXISTS (
                  SELECT 1 FROM master_services ms
                  WHERE ms.master_id = mp.id
                    AND ms.is_active = true
                    AND ms.name ILIKE '%' || CAST(:query AS TEXT) || '%'
              )
          )
          AND (
              :category IS NULL
              OR EXISTS (
                  SELECT 1 FROM master_services ms2
                  WHERE ms2.master_id = mp.id
                    AND ms2.is_active = true
                    AND ms2.category = CAST(:category AS TEXT)
              )
          )
        ORDER BY
            CASE WHEN :sort = 'RATING' THEN COALESCE(r.avg_rating, 0) ELSE 0 END DESC,
            CASE WHEN :sort = 'POPULAR' THEN COALESCE(b.booking_count, 0) * 3 + mp.favorites_count ELSE 0 END DESC,
            CASE WHEN :sort = 'NEWEST' THEN EXTRACT(EPOCH FROM mp.created_at) ELSE 0 END DESC,
            CASE WHEN sub.id IS NOT NULL THEN 0 ELSE 1 END,
            CASE WHEN mp.is_featured THEN 0 ELSE 1 END,
            COALESCE(r.avg_rating, 0) DESC
        """,
        nativeQuery = true,
    )
    fun searchMasters(
        @Param("query") query: String?,
        @Param("city") city: String?,
        @Param("salonId") salonId: UUID?,
        @Param("sort") sort: String,
        @Param("category") category: String? = null,
    ): List<MasterSearchProjection>
}
