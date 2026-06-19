package com.qleex.salons.repository

import com.qleex.salons.entity.Salon
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface SalonRepository : JpaRepository<Salon, UUID> {
    fun findByOwnerId(ownerId: UUID): Salon?
    fun findAllByIsActiveTrue(): List<Salon>
    fun findAllByIsActiveTrue(pageable: Pageable): Page<Salon>
    fun findAllByDeletionRequestedAtBeforeAndDeletionFinalizedAtIsNull(cutoff: Instant): List<Salon>
    fun findAllByNameContainingIgnoreCase(name: String, pageable: Pageable): Page<Salon>

    /** Geocode-backfill candidates: a typed address but no coordinates yet. */
    @Query(
        """
        SELECT s FROM Salon s
        WHERE s.latitude IS NULL
          AND s.address IS NOT NULL AND length(trim(s.address)) > 0
          AND s.isActive = true
        """,
    )
    fun findCoordlessWithAddress(pageable: Pageable): List<Salon>

    @Query(
        """
        SELECT count(s) FROM Salon s
        WHERE s.latitude IS NULL
          AND s.address IS NOT NULL AND length(trim(s.address)) > 0
          AND s.isActive = true
        """,
    )
    fun countCoordlessWithAddress(): Long

    /**
     * Spatial-aware salon listing. Mirrors MasterProfileRepository.searchMasters
     * pattern (file:50-189) with fewer tables:
     *
     *   * `ST_DWithin(location, point, radiusMeters)` for radius mode.
     *   * `ST_Intersects(location, ST_MakeEnvelope(bbox, 4326))` for viewport mode.
     *   * `ST_Distance(location, point)` for distance projection + DISTANCE sort.
     *
     * All spatial filters are composable (AND) — caller can pass both
     * bbox and radius and salons must satisfy both.
     *
     * `query`   — name ILIKE substring.
     * `city`    — exact city match (case-insensitive).
     * `sort`    — one of `DISTANCE | RATING | POPULAR | NEWEST | DEFAULT`.
     * `limit`   — hard cap. Callers use 500 for bbox-mode, 200 for default.
     */
    @Query(
        value = """
        SELECT
            s.id,
            s.name,
            s.logo_url AS "logoUrl",
            s.primary_color AS "primaryColor",
            s.description,
            s.city,
            s.address,
            s.short_address AS "shortAddress",
            s.landmark,
            s.latitude,
            s.longitude,
            s.precision_level AS "precisionLevel",
            COALESCE(mc.master_count, 0) AS "masterCount",
            r.avg_rating AS "avgRating",
            COALESCE(r.review_count, 0) AS "reviewCount",
            s.created_at AS "createdAt",
            CASE WHEN CAST(:lat AS DOUBLE PRECISION) IS NOT NULL AND s.location IS NOT NULL THEN
              ST_Distance(s.location, ST_SetSRID(ST_MakePoint(CAST(:lng AS DOUBLE PRECISION), CAST(:lat AS DOUBLE PRECISION)), 4326)::geography)
            ELSE NULL END AS "distanceMeters"
        FROM salons s
        LEFT JOIN LATERAL (
            SELECT COUNT(*)::INT AS master_count
            FROM master_profiles mp
            WHERE mp.salon_id = s.id AND mp.is_active = true
        ) mc ON true
        LEFT JOIN LATERAL (
            SELECT AVG(rv.rating)::DOUBLE PRECISION AS avg_rating,
                   COUNT(*)::BIGINT AS review_count
            FROM reviews rv
            JOIN master_profiles mp_r ON mp_r.id = rv.master_id
            WHERE mp_r.salon_id = s.id AND rv.moderation_status = 'APPROVED'
        ) r ON true
        WHERE s.is_active = true
          AND s.deletion_finalized_at IS NULL
          AND (:city IS NULL OR LOWER(s.city) = LOWER(CAST(:city AS TEXT)))
          AND (
              :query IS NULL
              OR s.name ILIKE '%' || CAST(:query AS TEXT) || '%' ESCAPE '\'
          )
          AND (CAST(:lat AS DOUBLE PRECISION) IS NULL OR (
              s.location IS NOT NULL
              AND ST_DWithin(
                s.location,
                ST_SetSRID(ST_MakePoint(CAST(:lng AS DOUBLE PRECISION), CAST(:lat AS DOUBLE PRECISION)), 4326)::geography,
                CAST(:radiusMeters AS INTEGER)
              )
          ))
          AND (CAST(:bboxMinLat AS DOUBLE PRECISION) IS NULL OR (
              s.location IS NOT NULL
              AND ST_Intersects(
                CAST(s.location AS geometry),
                ST_MakeEnvelope(
                  CAST(:bboxMinLng AS DOUBLE PRECISION),
                  CAST(:bboxMinLat AS DOUBLE PRECISION),
                  CAST(:bboxMaxLng AS DOUBLE PRECISION),
                  CAST(:bboxMaxLat AS DOUBLE PRECISION),
                  4326
                )
              )
          ))
          AND (:minRating IS NULL OR COALESCE(r.avg_rating, 0) >= CAST(:minRating AS DOUBLE PRECISION))
        ORDER BY
            CASE WHEN :sort = 'DISTANCE' AND CAST(:lat AS DOUBLE PRECISION) IS NOT NULL AND s.location IS NOT NULL THEN
              ST_Distance(s.location, ST_SetSRID(ST_MakePoint(CAST(:lng AS DOUBLE PRECISION), CAST(:lat AS DOUBLE PRECISION)), 4326)::geography)
            ELSE 2147483647 END ASC,
            CASE WHEN :sort = 'RATING' THEN COALESCE(r.avg_rating, 0) ELSE 0 END DESC,
            CASE WHEN :sort = 'POPULAR' THEN COALESCE(mc.master_count, 0) ELSE 0 END DESC,
            CASE WHEN :sort = 'NEWEST' THEN EXTRACT(EPOCH FROM s.created_at) ELSE 0 END DESC,
            COALESCE(r.avg_rating, 0) DESC,
            s.id
        LIMIT :limit OFFSET :offset
        """,
        nativeQuery = true,
    )
    fun searchSalons(
        @Param("query") query: String?,
        @Param("city") city: String?,
        @Param("sort") sort: String,
        @Param("minRating") minRating: Double? = null,
        @Param("lat") lat: Double? = null,
        @Param("lng") lng: Double? = null,
        @Param("radiusMeters") radiusMeters: Int? = null,
        @Param("bboxMinLat") bboxMinLat: Double? = null,
        @Param("bboxMinLng") bboxMinLng: Double? = null,
        @Param("bboxMaxLat") bboxMaxLat: Double? = null,
        @Param("bboxMaxLng") bboxMaxLng: Double? = null,
        @Param("limit") limit: Int = 200,
        @Param("offset") offset: Int = 0,
    ): List<SalonSearchProjection>

    /**
     * Count salons matching the same filters as `searchSalons`. Used to
     * populate the `total` field in SalonSearchResultDto so the frontend
     * can show "found N" + decide whether to nudge the user ("zoom in")
     * when the page cap is hit.
     *
     * MUST stay in lockstep with `searchSalons` WHERE clauses (including
     * the `minRating` rating JOIN) so `truncated = total > page.size`
     * never lies — otherwise UI shows "zoom in" when there's nothing
     * more to find, or hides the nudge when results are clipped.
     */
    @Query(
        value = """
        SELECT COUNT(*)
        FROM salons s
        LEFT JOIN LATERAL (
            SELECT AVG(rv.rating)::DOUBLE PRECISION AS avg_rating
            FROM reviews rv
            JOIN master_profiles mp_r ON mp_r.id = rv.master_id
            WHERE mp_r.salon_id = s.id AND rv.moderation_status = 'APPROVED'
        ) r ON true
        WHERE s.is_active = true
          AND s.deletion_finalized_at IS NULL
          AND (:city IS NULL OR LOWER(s.city) = LOWER(CAST(:city AS TEXT)))
          AND (
              :query IS NULL
              OR s.name ILIKE '%' || CAST(:query AS TEXT) || '%' ESCAPE '\'
          )
          AND (CAST(:lat AS DOUBLE PRECISION) IS NULL OR (
              s.location IS NOT NULL
              AND ST_DWithin(
                s.location,
                ST_SetSRID(ST_MakePoint(CAST(:lng AS DOUBLE PRECISION), CAST(:lat AS DOUBLE PRECISION)), 4326)::geography,
                CAST(:radiusMeters AS INTEGER)
              )
          ))
          AND (CAST(:bboxMinLat AS DOUBLE PRECISION) IS NULL OR (
              s.location IS NOT NULL
              AND ST_Intersects(
                CAST(s.location AS geometry),
                ST_MakeEnvelope(
                  CAST(:bboxMinLng AS DOUBLE PRECISION),
                  CAST(:bboxMinLat AS DOUBLE PRECISION),
                  CAST(:bboxMaxLng AS DOUBLE PRECISION),
                  CAST(:bboxMaxLat AS DOUBLE PRECISION),
                  4326
                )
              )
          ))
          AND (:minRating IS NULL OR COALESCE(r.avg_rating, 0) >= CAST(:minRating AS DOUBLE PRECISION))
        """,
        nativeQuery = true,
    )
    fun countSearchSalons(
        @Param("query") query: String?,
        @Param("city") city: String?,
        @Param("minRating") minRating: Double? = null,
        @Param("lat") lat: Double? = null,
        @Param("lng") lng: Double? = null,
        @Param("radiusMeters") radiusMeters: Int? = null,
        @Param("bboxMinLat") bboxMinLat: Double? = null,
        @Param("bboxMinLng") bboxMinLng: Double? = null,
        @Param("bboxMaxLat") bboxMaxLat: Double? = null,
        @Param("bboxMaxLng") bboxMaxLng: Double? = null,
    ): Long
}
