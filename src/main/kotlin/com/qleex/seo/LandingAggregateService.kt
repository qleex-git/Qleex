package com.qleex.seo

import com.qleex.common.config.CityRegistry
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterCatalogProperties
import com.qleex.masters.enums.ServiceCategory
import com.qleex.seo.dto.LandingCategoryDto
import com.qleex.seo.dto.LandingCityDto
import com.qleex.seo.dto.LandingSummaryDto
import com.qleex.seo.dto.LandingTopServiceDto
import com.qleex.seo.repository.LandingAggregateRepository
import org.springframework.cache.annotation.Cacheable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.RoundingMode
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Builds the fact block for a city / category / city×category SEO landing.
 *
 * Caching: Redis via the project's existing `CacheConfig` cache manager
 * (cache `landing-aggregates`, 10-minute TTL). Landing facts are supply
 * statistics, not booking state — a master joining is a 10-minute-late fact,
 * not a stale one, and the crawl volume these pages attract (every city ×
 * every category is a URL) makes an uncached DB round trip per hit the wrong
 * default. The `ResilientCacheErrorHandler` already in place means a Redis
 * outage degrades to direct queries rather than 500s.
 */
@Service
@Transactional(readOnly = true)
class LandingAggregateService(
    private val repository: LandingAggregateRepository,
    private val catalogProperties: MasterCatalogProperties,
) {

    companion object {
        /**
         * Popular-services strip size. Bounded because this is an anonymous
         * public endpoint — without a cap it becomes a service-catalog dump.
         * 8 is what a landing renders above the fold.
         */
        const val TOP_SERVICES_LIMIT = 8

        /**
         * Rolling window for the completed-appointments counter.
         *
         * A lifetime total is the weaker signal AND the more expensive query:
         * it only ever grows (so it says nothing about whether the platform is
         * busy *now*) and it must traverse every COMPLETED booking ever
         * recorded. 90 days is one full seasonal quarter — long enough that a
         * quiet fortnight does not visibly dent the figure, short enough that
         * it is recognisably a claim about the present.
         *
         * Cost is bounded by `idx_bookings_completed_window` (V82), whose key
         * leads on `completed_at` — the window is a range scan, not a filter.
         */
        const val COMPLETED_BOOKINGS_WINDOW_DAYS = 90L

        /**
         * k-anonymity floor for the completed-appointments counter.
         *
         * The other figures in this DTO describe a population. This one
         * describes *activity*, and activity divided by a known-tiny population
         * is an individual's business volume. With one visible master in a city
         * the counter IS that master's 90-day workload; with two, either one can
         * subtract their own and read the other's. Three is the smallest scope
         * where the number stops being attributable — below it the field is
         * `null` (undisclosed), which the frontend already treats as "no chip".
         *
         * Suppression is on the MASTER count, not on the booking count: gating
         * on "the number is small" would leak the very thing it hides (a
         * disappearing chip would announce «мало записей»), and it would keep
         * the leak open for a single high-volume master in an empty city.
         */
        /*
         * Раньше было 3, поднято после ревью безопасности 2026-07-21.
         *
         * Порог k-анонимности должен переживать не только естественную группу, но и
         * СФАБРИКОВАННУЮ. При floor=3 атакующий регистрирует два подставных профиля
         * мастера в том же городе и категории, что и цель, которая сейчас ниже порога,
         * доводит счётчик ровно до 3 — и раскрытая цифра, поскольку у подставных нулевая
         * загрузка, оказывается ТОЧНЫМ объёмом цели за 90 дней. При floor=5 ту же атаку
         * нужно вести четырьмя одобренными профилями, а модерация — платный барьер.
         */
        const val MIN_MASTERS_FOR_BOOKING_COUNT = 5

        /** ADR 0007 — API speaks Int rubles, storage speaks Long kopecks. */
        private fun Long?.toRubles(): Int? = this?.let { (it / 100).toInt() }
    }

    /**
     * @param citySlug city slug from the landing URL (`/[citySlug]/…`), or null
     *   for a nationwide landing. Must be a real [CityRegistry] slug — an
     *   unknown slug is a 404 because no landing should exist for it. This is
     *   distinct from a *known* city with no supply, which returns 200 + zeros.
     * @param category service category, or null for an all-categories landing.
     *   Bound by `ServiceCategoryConverter`, so retired taxonomy-v1 names still
     *   resolve and unknown values are rejected as 400 before reaching here.
     */
    @Cacheable(
        "landing-aggregates",
        key = "T(String).valueOf(#citySlug ?: 'all') + ':' + T(String).valueOf(#category?.name() ?: 'all')",
    )
    fun summary(citySlug: String?, category: ServiceCategory?): LandingSummaryDto {
        val city = citySlug?.let { slug ->
            CityRegistry.cities.firstOrNull { it.slug == slug }
                ?: throw NotFoundException("City not found: $slug")
        }

        // master_profiles.city stores the display name ("Москва"), not the URL slug.
        val cityName = city?.name
        val categoryName = category?.name
        val requireTax = catalogProperties.requireTaxDeclaration

        val supply = repository.aggregateSupply(cityName, categoryName, requireTax)
        val prices = repository.aggregatePrices(cityName, categoryName, requireTax)
        val masterCount = supply.getMasterCount().toInt()

        // Skip the third query when the scope is provably empty — a crawler
        // hitting the long tail of empty city×category URLs is the common case.
        val topServices = if (masterCount == 0) {
            emptyList()
        } else {
            repository.topServices(cityName, categoryName, requireTax, TOP_SERVICES_LIMIT).map {
                LandingTopServiceDto(
                    name = it.getName().trim(),
                    masterCount = it.getMasterCount().toInt(),
                    priceFromRubles = it.getMinPriceKopecks().toRubles(),
                )
            }
        }

        // Fourth query, and the only one that touches `bookings`. Skipped
        // entirely below the disclosure floor — which also means the long tail
        // of thin city×category landings never pays for it.
        val completedBookingCount = if (masterCount < MIN_MASTERS_FOR_BOOKING_COUNT) {
            null
        } else {
            repository.countCompletedBookings(
                cityName,
                categoryName,
                requireTax,
                Instant.now().minus(COMPLETED_BOOKINGS_WINDOW_DAYS, ChronoUnit.DAYS),
            ).toInt()
        }

        return LandingSummaryDto(
            city = city?.let {
                LandingCityDto(
                    id = it.id,
                    name = it.name,
                    namePrepositional = it.namePrepositional,
                    slug = it.slug,
                )
            },
            category = category?.let {
                LandingCategoryDto(id = it.name, name = it.displayName, order = it.sortOrder)
            },
            masterCount = masterCount,
            serviceCount = prices.getServiceCount().toInt(),
            priceFromRubles = prices.getMinPriceKopecks().toRubles(),
            priceMedianRubles = prices.getMedianPriceKopecks().toRubles(),
            avgRating = supply.getAvgRating()?.setScale(1, RoundingMode.HALF_UP)?.toDouble(),
            reviewCount = supply.getReviewCount().toInt(),
            completedBookingCount = completedBookingCount,
            topServices = topServices,
            hasSupply = masterCount > 0,
        )
    }
}
