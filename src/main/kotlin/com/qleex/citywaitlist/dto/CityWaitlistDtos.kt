package com.qleex.citywaitlist.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

/**
 * Request body for `POST /api/v1/public/city-waitlist`. `cityName` is required and non-blank
 * (blank → 400 via [org.springframework.web.bind.MethodArgumentNotValidException]); `citySlug`
 * (the canonical CityRegistry slug, when the front-end knows it) and `query` (the search that
 * returned an empty catalog) are optional context.
 */
data class CityWaitlistSubscribeRequest(
    @field:NotBlank(message = "cityName обязателен")
    @field:Size(max = 120, message = "cityName не должен превышать 120 символов")
    val cityName: String,

    @field:Size(max = 160, message = "citySlug не должен превышать 160 символов")
    val citySlug: String? = null,

    @field:Size(max = 300, message = "query не должен превышать 300 символов")
    val query: String? = null,
)

/**
 * Result of a subscribe call. [subscribed] is always `true` on a 200 — the demand row exists,
 * whether it was newly inserted or an idempotent hit on an existing one.
 */
data class CityWaitlistSubscriptionDto(
    val id: UUID,
    val cityName: String,
    val citySlug: String?,
    val query: String?,
    val subscribed: Boolean,
    val createdAt: Instant,
)

/**
 * One row of the admin demand list: a city with its total demand count and when it was last
 * requested. Built directly by the JPQL constructor expression in
 * [com.qleex.citywaitlist.repository.CityWaitlistSubscriptionRepository.aggregateDemandByCity].
 */
data class CityWaitlistDemandDto(
    val cityName: String,
    val citySlug: String?,
    val subscriptionCount: Long,
    val lastRequestedAt: Instant,
)
