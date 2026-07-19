package com.qleex.citywaitlist.repository

import com.qleex.citywaitlist.dto.CityWaitlistDemandDto
import com.qleex.citywaitlist.entity.CityWaitlistSubscription
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface CityWaitlistSubscriptionRepository : JpaRepository<CityWaitlistSubscription, UUID> {

    /** Anti-abuse cap helper — how many distinct (city, query) demand rows this user already has. */
    fun countByUserId(userId: UUID): Long

    /**
     * The existing authenticated-subscriber row matching (user, city, query) — case-insensitively,
     * with a NULL/blank query normalised to an empty string. Mirrors the `uq_city_waitlist_authed`
     * unique index (V71) so the idempotent-subscribe pre-check and the DB guard agree on what
     * "the same subscription" means. `queryKey` is the already-normalised query or "" (never null),
     * which also sidesteps null-parameter typing inside the function expression.
     */
    @Query(
        """
        SELECT s FROM CityWaitlistSubscription s
        WHERE s.userId = :userId
          AND LOWER(s.cityName) = LOWER(:cityName)
          AND LOWER(COALESCE(s.query, '')) = LOWER(:queryKey)
        """,
    )
    fun findAuthedMatch(
        @Param("userId") userId: UUID,
        @Param("cityName") cityName: String,
        @Param("queryKey") queryKey: String,
    ): CityWaitlistSubscription?

    /**
     * Demand grouped by city, busiest first — the admin "which cities should we launch next" view.
     * Constructor-expression projection straight into [CityWaitlistDemandDto] (same pattern as
     * `EmailCampaignSendRepository.countWindowEvents`).
     *
     * Groups on `LOWER(cityName)` ONLY (not slug, not raw case): the four clients (web / TG / Android
     * / iOS) may send a city with or without `citySlug` and in varying case, and grouping on the raw
     * (cityName, citySlug) pair would split one city's demand across several rows and silently
     * under-rank it. A representative display name (`MIN(cityName)`) and a non-null slug when any
     * client supplied one (`MAX(citySlug)`) are projected for display.
     */
    @Query(
        """
        SELECT new com.qleex.citywaitlist.dto.CityWaitlistDemandDto(
            MIN(s.cityName), MAX(s.citySlug), COUNT(s), MAX(s.createdAt)
        )
        FROM CityWaitlistSubscription s
        GROUP BY LOWER(s.cityName)
        ORDER BY COUNT(s) DESC, MAX(s.createdAt) DESC
        """,
    )
    fun aggregateDemandByCity(pageable: Pageable): List<CityWaitlistDemandDto>
}
