package com.qleex.seo.repository

import com.qleex.masters.entity.MasterProfile
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * Read-only aggregates behind the public SEO landings. Three cheap queries,
 * no entity hydration, no N+1 — every one is an index-supported aggregate over
 * `master_profiles` (+ `master_services` where prices are involved).
 *
 * **The WHERE clause is the public-visibility predicate** and MUST stay in
 * lockstep with [com.qleex.masters.MasterVisibilityPolicy],
 * `MasterProfileRepository.searchMasters` and
 * [com.qleex.seo.SitemapService]. If a landing advertises "12 мастеров" while
 * the catalog it links to shows 9, that divergence is the bug.
 *
 * Why the review signal costs nothing: `master_profiles.avg_rating` /
 * `review_count` are denormalized columns (maintained by
 * `MasterProfileRepository.refreshRatingCache`), so the rating fold rides the
 * same row scan as the master count — the `reviews` table is never touched.
 *
 * `CAST(:param AS text) IS NULL OR …` rather than a bare `:param IS NULL`:
 * Postgres cannot infer the type of a bare bind parameter in a null-test, and
 * without the cast the query fails with "could not determine data type of
 * parameter". The cast also keeps the predicate a constant-folded no-op when
 * the scope is unset, so the nationwide/all-categories variants do not pay for
 * the filter.
 *
 * Indexes (V80): `idx_master_profiles_city_lower_visible` on `lower(city)`
 * (the raw-`city` baseline index cannot serve the case-insensitive match) and
 * `idx_master_services_category_master_price`.
 */
interface LandingAggregateRepository : Repository<MasterProfile, UUID> {

    /**
     * Master supply + review signal for a (city?, category?) scope.
     *
     * Always returns exactly one row — `COUNT(*)` without `GROUP BY` — so an
     * empty scope yields an explicit zero rather than no row. That is what
     * makes zero-supply representable without a 404.
     *
     * The rating is weighted by `review_count`, not a flat average of
     * per-master averages: one 5.0-rated master with a single review must not
     * outweigh a 4.5-rated master with two hundred.
     */
    @Query(
        value = """
        SELECT COUNT(*)                                     AS "masterCount",
               COALESCE(SUM(mp.review_count), 0)            AS "reviewCount",
               CASE WHEN COALESCE(SUM(mp.review_count), 0) = 0 THEN NULL
                    ELSE SUM(mp.avg_rating * mp.review_count) / SUM(mp.review_count)
               END                                          AS "avgRating"
        FROM master_profiles mp
        JOIN users u ON u.id = mp.user_id
        WHERE mp.is_active = true
          AND u.status = 'ACTIVE'
          AND mp.moderation_status = 'APPROVED'
          AND (:requireTax = false OR mp.tax_status <> 'NOT_SET')
          AND (CAST(:city AS text) IS NULL OR lower(mp.city) = lower(CAST(:city AS text)))
          AND (
                CAST(:category AS text) IS NULL
                OR EXISTS (
                    SELECT 1 FROM master_services ms
                    WHERE ms.master_id = mp.id
                      AND ms.is_active = true
                      AND ms.category = CAST(:category AS text)
                )
              )
        """,
        nativeQuery = true,
    )
    fun aggregateSupply(
        @Param("city") city: String?,
        @Param("category") category: String?,
        @Param("requireTax") requireTax: Boolean,
    ): LandingSupplyProjection

    /**
     * Price aggregates for the same scope.
     *
     * `serviceCount` counts every active matching service, but the price
     * aggregates are `FILTER`ed to `price_kopecks > 0`: a 0-kopeck row means
     * "цена по запросу", and rendering «от 0 ₽» off it would be a lie, not a
     * fact. Postgres allows `FILTER` on ordered-set aggregates, so the median
     * uses the identical subset as the minimum.
     */
    @Query(
        value = """
        SELECT COUNT(*)                                                     AS "serviceCount",
               MIN(ms.price_kopecks) FILTER (WHERE ms.price_kopecks > 0)    AS "minPriceKopecks",
               CAST(
                 percentile_cont(0.5) WITHIN GROUP (ORDER BY ms.price_kopecks)
                   FILTER (WHERE ms.price_kopecks > 0)
                 AS bigint
               )                                                            AS "medianPriceKopecks"
        FROM master_services ms
        JOIN master_profiles mp ON mp.id = ms.master_id
        JOIN users u ON u.id = mp.user_id
        WHERE ms.is_active = true
          AND (CAST(:category AS text) IS NULL OR ms.category = CAST(:category AS text))
          AND mp.is_active = true
          AND u.status = 'ACTIVE'
          AND mp.moderation_status = 'APPROVED'
          AND (:requireTax = false OR mp.tax_status <> 'NOT_SET')
          AND (CAST(:city AS text) IS NULL OR lower(mp.city) = lower(CAST(:city AS text)))
        """,
        nativeQuery = true,
    )
    fun aggregatePrices(
        @Param("city") city: String?,
        @Param("category") category: String?,
        @Param("requireTax") requireTax: Boolean,
    ): LandingPriceProjection

    /**
     * The "popular services inside this category" strip.
     *
     * Rows fold on `lower(btrim(name))` so «Женская стрижка», «женская стрижка»
     * and «  Женская Стрижка  » are one entry, ranked by how many distinct
     * masters offer it. `MIN(name)` picks a deterministic representative
     * spelling; the name tiebreak keeps ordering stable across calls (a landing
     * whose strip reshuffles on every crawl looks like churn to a crawler).
     *
     * `:limit` is always caller-supplied and bounded
     * ([com.qleex.seo.LandingAggregateService.TOP_SERVICES_LIMIT]) — this is a
     * public endpoint and must not be usable to dump the service catalog.
     */
    @Query(
        value = """
        SELECT MIN(ms.name)                                                 AS "name",
               COUNT(DISTINCT ms.master_id)                                 AS "masterCount",
               MIN(ms.price_kopecks) FILTER (WHERE ms.price_kopecks > 0)    AS "minPriceKopecks"
        FROM master_services ms
        JOIN master_profiles mp ON mp.id = ms.master_id
        JOIN users u ON u.id = mp.user_id
        WHERE ms.is_active = true
          AND (CAST(:category AS text) IS NULL OR ms.category = CAST(:category AS text))
          AND mp.is_active = true
          AND u.status = 'ACTIVE'
          AND mp.moderation_status = 'APPROVED'
          AND (:requireTax = false OR mp.tax_status <> 'NOT_SET')
          AND (CAST(:city AS text) IS NULL OR lower(mp.city) = lower(CAST(:city AS text)))
        GROUP BY lower(btrim(ms.name))
        ORDER BY COUNT(DISTINCT ms.master_id) DESC, MIN(ms.name) ASC
        LIMIT :limit
        """,
        nativeQuery = true,
    )
    fun topServices(
        @Param("city") city: String?,
        @Param("category") category: String?,
        @Param("requireTax") requireTax: Boolean,
        @Param("limit") limit: Int,
    ): List<LandingTopServiceProjection>

    /**
     * Completed appointments in scope inside a rolling window — the «N записей»
     * trust counter.
     *
     * **Status predicate: `status = 'COMPLETED'` and nothing else.** `PENDING` /
     * `CONFIRMED` are intentions, not outcomes; `CLIENT_ARRIVED` is mid-visit;
     * `CANCELLED` and `NO_SHOW` are the two outcomes a public counter must never
     * be able to absorb. The window column `completed_at` reinforces it — it is
     * only ever set on the transition into COMPLETED, so a row missing it drops
     * out of the range predicate on its own.
     *
     * **Window, not all-time** ([com.qleex.seo.LandingAggregateService.COMPLETED_BOOKINGS_WINDOW_DAYS]).
     * Two reasons, one honest and one cheap: a monotone lifetime total says
     * nothing about whether the platform is alive *today*, and the predicate is
     * a bounded range scan on `idx_bookings_completed_window` (V82,
     * `(completed_at, master_id) WHERE status = 'COMPLETED'`) whose cost does
     * not grow with accumulated history. `master_id` is in that index key
     * precisely so this scan stays index-only and feeds the `master_profiles`
     * join without a heap fetch per row.
     *
     * The visibility predicate is the same one the other three aggregates use —
     * a landing must not count visits belonging to masters its own catalog
     * refuses to show. It is deliberately evaluated against the master's
     * **current** state, not the state at booking time: the figure describes
     * the supply the visitor can actually reach.
     *
     * The category leg differs from [aggregateSupply] on purpose: it resolves
     * the booking's OWN service (`ms.id = b.service_id`, an FK/PK lookup)
     * instead of asking whether the master happens to offer the category today,
     * and it does NOT require `ms.is_active`. A visit that happened is a fact;
     * soft-deleting the service afterwards does not un-happen it.
     */
    @Query(
        value = """
        SELECT COUNT(*)
        FROM bookings b
        JOIN master_profiles mp ON mp.id = b.master_id
        JOIN users u ON u.id = mp.user_id
        WHERE b.status = 'COMPLETED'
          AND b.completed_at >= :since
          AND mp.is_active = true
          AND u.status = 'ACTIVE'
          AND mp.moderation_status = 'APPROVED'
          AND (:requireTax = false OR mp.tax_status <> 'NOT_SET')
          AND (CAST(:city AS text) IS NULL OR lower(mp.city) = lower(CAST(:city AS text)))
          AND (
                CAST(:category AS text) IS NULL
                OR EXISTS (
                    SELECT 1 FROM master_services ms
                    WHERE ms.id = b.service_id
                      AND ms.category = CAST(:category AS text)
                )
              )
        """,
        nativeQuery = true,
    )
    fun countCompletedBookings(
        @Param("city") city: String?,
        @Param("category") category: String?,
        @Param("requireTax") requireTax: Boolean,
        @Param("since") since: Instant,
    ): Long
}

/** Supply + review signal for one landing scope. */
interface LandingSupplyProjection {
    fun getMasterCount(): Long
    fun getReviewCount(): Long

    /** Weighted mean rating; null when no reviews exist in scope. */
    fun getAvgRating(): BigDecimal?
}

/** Price aggregates for one landing scope. Kopecks — converted to rubles in the DTO layer. */
interface LandingPriceProjection {
    fun getServiceCount(): Long
    fun getMinPriceKopecks(): Long?
    fun getMedianPriceKopecks(): Long?
}

/** One row of the popular-services strip. */
interface LandingTopServiceProjection {
    fun getName(): String
    fun getMasterCount(): Long
    fun getMinPriceKopecks(): Long?
}
