package com.qleex.seo

import com.qleex.common.response.ApiResponse
import com.qleex.masters.enums.ServiceCategory
import com.qleex.seo.dto.LandingSummaryDto
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Duration

/**
 * Public aggregates for the SEO landings (`/[citySlug]`, `/[categorySlug]`,
 * `/[citySlug]/[categorySlug]`).
 *
 * One endpoint serves all three landing shapes because they render the same
 * fact block over a narrower scope — a path-per-shape design would have made
 * `/landings/category/{x}` ambiguous with `/landings/{citySlug}/{x}`, and would
 * have tripled the cache keys and rate-limit buckets for no gain. The frontend
 * makes exactly one call per landing.
 *
 * Rate limit: `landing_aggregates` bucket in `RateLimitFilter`.
 */
@RestController
class LandingAggregateController(
    private val landingAggregateService: LandingAggregateService,
) {

    /**
     * Same 1-hour public cache posture as the sitemap next door: these are
     * crawler-facing pages whose facts move on the order of days, and the CDN /
     * browser layer should absorb the repeat traffic before Redis does.
     */
    private val cacheControl: CacheControl = CacheControl.maxAge(Duration.ofHours(1)).cachePublic()

    /**
     * `GET /api/v1/public/landings/summary?city={slug}&category={CATEGORY}`
     *
     * Both params optional:
     * - neither → nationwide, all categories
     * - `city` only → city landing
     * - `category` only → category landing
     * - both → city×category landing
     *
     * 404 only for an unknown city slug (no landing should exist for it).
     * A known city with zero supply is 200 with `hasSupply: false` — that is
     * the signal the frontend turns into `noindex`, and it must be
     * distinguishable from "this URL is not a thing".
     */
    @GetMapping("/api/v1/public/landings/summary", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun landingSummary(
        @RequestParam(required = false) city: String?,
        @RequestParam(required = false) category: ServiceCategory?,
    ): ResponseEntity<ApiResponse<LandingSummaryDto>> =
        ResponseEntity.ok()
            .cacheControl(cacheControl)
            .body(ApiResponse.success(landingAggregateService.summary(city, category)))
}
