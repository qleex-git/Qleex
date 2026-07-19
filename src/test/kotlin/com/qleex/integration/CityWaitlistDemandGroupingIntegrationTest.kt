package com.qleex.integration

import com.qleex.citywaitlist.CityWaitlistService
import com.qleex.citywaitlist.entity.CityWaitlistSubscription
import com.qleex.citywaitlist.repository.CityWaitlistSubscriptionRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * Real-Postgres coverage for the `LOWER(cityName)` grouping fix (385a4e4f) AND the `Pageable`
 * bound on the demand aggregate.
 *
 * The four clients (web / TG / Android / iOS) may send a city with varying case and with or
 * without a `citySlug`; grouping on the raw `(cityName, citySlug)` pair split one city's demand
 * across several rows and silently under-ranked it. This locks the fix — a revert to
 * `GROUP BY cityName, citySlug`, or a `Pageable` that Spring Data can't apply to this GROUP BY
 * constructor-projection, fails here (mock tests can't catch either, since both are SQL semantics).
 */
class CityWaitlistDemandGroupingIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var cityWaitlistRepository: CityWaitlistSubscriptionRepository

    @Autowired
    lateinit var cityWaitlistService: CityWaitlistService

    @BeforeEach
    fun clearWaitlist() {
        cityWaitlistRepository.deleteAll()
    }

    @Test
    fun `demand collapses case and slug variants of one city into a single ranked group`() {
        // Same city, three spellings, differing slug presence — must collapse into ONE group of 3.
        cityWaitlistRepository.save(CityWaitlistSubscription(userId = null, cityName = "Казань", citySlug = "kazan", query = null))
        cityWaitlistRepository.save(CityWaitlistSubscription(userId = null, cityName = "казань", citySlug = null, query = "маникюр"))
        cityWaitlistRepository.save(CityWaitlistSubscription(userId = null, cityName = "КАЗАНЬ", citySlug = "KAZAN", query = null))
        // A different, smaller city — must rank BELOW Казань (COUNT DESC).
        cityWaitlistRepository.save(CityWaitlistSubscription(userId = null, cityName = "Сочи", citySlug = "sochi", query = null))

        val demand = cityWaitlistService.demandByCity()

        assertEquals(2, demand.size, "case/slug variants of one city must not fragment into extra rows")
        // demand[0] is the Казань group (its display name is MIN(cityName), collation-dependent, so
        // assert the aggregate, not the exact casing).
        assertEquals(3L, demand[0].subscriptionCount, "all three Казань spellings collapse into one group")
        assertEquals("Сочи", demand[1].cityName)
        assertEquals(1L, demand[1].subscriptionCount)
    }
}
