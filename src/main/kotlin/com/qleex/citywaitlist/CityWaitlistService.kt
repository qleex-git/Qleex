package com.qleex.citywaitlist

import com.qleex.citywaitlist.dto.CityWaitlistDemandDto
import com.qleex.citywaitlist.dto.CityWaitlistSubscriptionDto
import com.qleex.citywaitlist.entity.CityWaitlistSubscription
import com.qleex.citywaitlist.repository.CityWaitlistSubscriptionRepository
import com.qleex.common.exception.BusinessRuleException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * CLIENT-side city demand waitlist. A visitor who hits an empty catalog for a city with no masters
 * asks to be notified when masters appear. Both anonymous (`userId == null`) and authenticated
 * subscribers are supported.
 *
 * Idempotency: an authenticated user re-subscribing to the same (city, query) returns the SAME row
 * (no duplicate) — enforced by a pre-check and, on a concurrent race, by the partial unique index
 * `uq_city_waitlist_authed` (V71). Anonymous rows are intentionally NOT deduped (see the V71
 * comment): with no server-side visitor identity, each anonymous submit is a distinct demand vote.
 */
@Service
class CityWaitlistService(
    private val repository: CityWaitlistSubscriptionRepository,
) {
    companion object {
        /**
         * Basic anti-abuse: a single authenticated user can register demand for at most this many
         * distinct (city, query) pairs. Well above any realistic number of cities a person waits on.
         */
        const val MAX_SUBSCRIPTIONS_PER_USER = 50L

        /**
         * Hard cap on the admin demand aggregate. The endpoint is a permitAll anonymous write with
         * no dedup for anonymous rows, so a flood of distinct garbage cityNames could grow the
         * demand table — and this aggregate's result set / JSON payload — without bound. Far above
         * the number of real cities we'd launch into; the top-N by demand is all the view needs.
         */
        const val MAX_DEMAND_CITIES = 500

        private val WHITESPACE = Regex("\\s+")
    }

    // Deliberately NOT @Transactional. The authed race-recovery relies on the
    // saveAndFlush unique-violation being isolated to its OWN transaction: under a
    // single surrounding @Transactional a DataIntegrityViolationException aborts the
    // Postgres transaction (and marks it rollback-only), so the recovery
    // findAuthedMatch in the same tx would itself fail ("current transaction is
    // aborted") instead of returning the row that won the race. Each repository call
    // here runs in its own tx (Spring Data default), so the failed insert can't poison
    // the recovery read. The per-user cap is a soft anti-abuse guard, so its
    // non-atomicity vs. the insert is acceptable; the DB unique index is the hard
    // dedup guarantee.
    fun subscribe(
        userId: UUID?,
        cityName: String,
        citySlug: String?,
        query: String?,
    ): CityWaitlistSubscriptionDto {
        val city = normalizeCity(cityName)
        val slug = citySlug?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        val q = query?.trim()?.takeIf { it.isNotBlank() }

        if (userId == null) {
            // Anonymous — every submit is a distinct demand vote (no dedup, see V71).
            return repository.save(
                CityWaitlistSubscription(userId = null, cityName = city, citySlug = slug, query = q),
            ).toDto()
        }

        // Authenticated — idempotent on (user, city, query).
        repository.findAuthedMatch(userId, city, q ?: "")?.let { return it.toDto() }

        if (repository.countByUserId(userId) >= MAX_SUBSCRIPTIONS_PER_USER) {
            throw BusinessRuleException("Достигнут лимит подписок на города")
        }

        return try {
            repository.saveAndFlush(
                CityWaitlistSubscription(userId = userId, cityName = city, citySlug = slug, query = q),
            ).toDto()
        } catch (_: DataIntegrityViolationException) {
            // A concurrent insert raced past the pre-check and hit uq_city_waitlist_authed. The
            // desired end-state (the user is subscribed) already holds — return it idempotently.
            repository.findAuthedMatch(userId, city, q ?: "")?.toDto()
                ?: throw BusinessRuleException("Не удалось сохранить подписку, повторите попытку")
        }
    }

    /** Demand grouped by city, busiest first — the admin "which cities to launch next" view. */
    @Transactional(readOnly = true)
    fun demandByCity(): List<CityWaitlistDemandDto> =
        repository.aggregateDemandByCity(PageRequest.of(0, MAX_DEMAND_CITIES))

    private fun normalizeCity(cityName: String): String {
        val normalized = cityName.trim().replace(WHITESPACE, " ")
        require(normalized.isNotBlank()) { "cityName must not be blank" }
        return normalized
    }

    private fun CityWaitlistSubscription.toDto() = CityWaitlistSubscriptionDto(
        id = requireNotNull(id) { "persisted subscription must have an id" },
        cityName = cityName,
        citySlug = citySlug,
        query = query,
        subscribed = true,
        createdAt = createdAt,
    )
}
