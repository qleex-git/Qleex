package com.qleex.seo.dto

/**
 * SEO landing aggregates — the real, verifiable facts a city / category /
 * city×category landing page renders instead of boilerplate.
 *
 * Money follows ADR 0007: **Int rubles** on the wire, `Long` kopecks in the
 * JVM, `BIGINT` kopecks in Postgres. The API never speaks kopecks.
 *
 * Zero supply is representable and honest: [masterCount] `0`, price/rating
 * `null`, [topServices] empty, [hasSupply] `false`. The endpoint does NOT
 * 404 for a real-but-empty scope — the frontend turns [hasSupply] `false`
 * into `noindex` and a waitlist CTA.
 */
data class LandingSummaryDto(
    /** Null when the landing is nationwide (no city in the URL). */
    val city: LandingCityDto?,
    /** Null when the landing spans every category. */
    val category: LandingCategoryDto?,
    /** Publicly visible masters in scope. Distinct — a master with 5 matching services counts once. */
    val masterCount: Int,
    /** Active services in scope, including price-on-request (0 ₽) ones. */
    val serviceCount: Int,
    /** «от X ₽». Computed over priced services only (0-kopeck rows excluded). Null when none. */
    val priceFromRubles: Int?,
    /** Median price across the same priced-services set. Null when none. */
    val priceMedianRubles: Int?,
    /** Review-count-weighted mean, 1 decimal. Null when nobody in scope has a review. */
    val avgRating: Double?,
    /** Sum of approved reviews across masters in scope. */
    val reviewCount: Int,
    /**
     * Appointments actually completed in scope over the last
     * [com.qleex.seo.LandingAggregateService.COMPLETED_BOOKINGS_WINDOW_DAYS]
     * days — `status = 'COMPLETED'` only, never a cancellation or a no-show.
     *
     * A **rolling window**, not a lifetime total: "N визитов за 90 дней" is a
     * liveness signal, a lifetime total is a number that can only go up and
     * says nothing about today.
     *
     * `null` = **not disclosable**, and it is the one field here where null is
     * a privacy decision rather than an absence of data. Below
     * [com.qleex.seo.LandingAggregateService.MIN_MASTERS_FOR_BOOKING_COUNT]
     * masters in scope the count stops being an aggregate and becomes one
     * master's business volume — a thin-city landing would otherwise publish
     * exactly how much work a nameable person did. `0` stays a legitimate,
     * publishable value once the scope is wide enough: an honest zero, never
     * rounded or padded.
     */
    val completedBookingCount: Int?,
    /** Most-offered concrete services within scope, ranked by how many masters offer them. */
    val topServices: List<LandingTopServiceDto>,
    /** `masterCount > 0`. Drives index / noindex on the frontend. */
    val hasSupply: Boolean,
)

data class LandingCityDto(
    val id: String,
    val name: String,
    /** [name] in the Russian prepositional case — «в Москве», not «в Москва». */
    val namePrepositional: String,
    val slug: String,
)

data class LandingCategoryDto(
    /** The `ServiceCategory` enum name — same vocabulary as `/api/v1/public/service-categories`. */
    val id: String,
    /** RU display label. */
    val name: String,
    val order: Int,
)

data class LandingTopServiceDto(
    /** Representative spelling; rows are folded case- and whitespace-insensitively. */
    val name: String,
    /** Distinct publicly visible masters offering it in scope. */
    val masterCount: Int,
    /** Cheapest priced offering, Int rubles. Null when every offering is price-on-request. */
    val priceFromRubles: Int?,
)
