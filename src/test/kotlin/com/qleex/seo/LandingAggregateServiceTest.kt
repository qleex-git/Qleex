package com.qleex.seo

import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterCatalogProperties
import com.qleex.masters.enums.ServiceCategory
import com.qleex.seo.repository.LandingAggregateRepository
import com.qleex.seo.repository.LandingPriceProjection
import com.qleex.seo.repository.LandingSupplyProjection
import com.qleex.seo.repository.LandingTopServiceProjection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * Unit contract for the SEO landing aggregate service — the shape the
 * `/[citySlug]`, `/[categorySlug]` and `/[citySlug]/[categorySlug]` landings
 * consume.
 *
 * Pins the three things a frontend agent cannot recover from reading the DB:
 *  1. money leaves as **Int RUBLES** (ADR 0007) even though it is Long kopecks
 *     in the JVM and BIGINT kopecks in Postgres;
 *  2. zero supply is an explicit zero/null shape (never a 404, never fabricated) —
 *     that is what drives `noindex` on the frontend;
 *  3. the city **slug** the URL carries is translated to the city **name** the
 *     `master_profiles.city` column actually stores before it reaches SQL.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LandingAggregateServiceTest {

    private val repository: LandingAggregateRepository = mock()

    private fun service(requireTax: Boolean = false) =
        LandingAggregateService(repository, MasterCatalogProperties(requireTaxDeclaration = requireTax))

    private fun supply(masters: Long, reviews: Long, rating: BigDecimal?): LandingSupplyProjection =
        mock {
            on { getMasterCount() } doReturn masters
            on { getReviewCount() } doReturn reviews
            on { getAvgRating() } doReturn rating
        }

    private fun price(services: Long, min: Long?, median: Long?): LandingPriceProjection =
        mock {
            on { getServiceCount() } doReturn services
            on { getMinPriceKopecks() } doReturn min
            on { getMedianPriceKopecks() } doReturn median
        }

    private fun topService(name: String, masters: Long, min: Long?): LandingTopServiceProjection =
        mock {
            on { getName() } doReturn name
            on { getMasterCount() } doReturn masters
            on { getMinPriceKopecks() } doReturn min
        }

    private fun stub(
        supply: LandingSupplyProjection,
        price: LandingPriceProjection,
        top: List<LandingTopServiceProjection> = emptyList(),
        completedBookings: Long = 0L,
    ) {
        whenever(repository.aggregateSupply(anyOrNull(), anyOrNull(), any())).thenReturn(supply)
        whenever(repository.aggregatePrices(anyOrNull(), anyOrNull(), any())).thenReturn(price)
        whenever(repository.topServices(anyOrNull(), anyOrNull(), any(), any())).thenReturn(top)
        whenever(repository.countCompletedBookings(anyOrNull(), anyOrNull(), any(), any()))
            .thenReturn(completedBookings)
    }

    // ── money conversion ──────────────────────────────────────────────────────

    @Test
    fun `kopecks are converted to Int rubles on the way out`() {
        stub(
            supply(masters = 12, reviews = 134, rating = BigDecimal("4.68")),
            price(services = 47, min = 150_000L, median = 250_000L),
            listOf(topService("Женская стрижка", 7, 150_000L)),
        )

        val result = service().summary(citySlug = "moscow", category = ServiceCategory.HAIRCUTS)

        assertEquals(1500, result.priceFromRubles)
        assertEquals(2500, result.priceMedianRubles)
        assertEquals(1500, result.topServices.single().priceFromRubles)
    }

    @Test
    fun `sub-ruble remainder truncates like the rest of the API`() {
        stub(
            supply(masters = 1, reviews = 0, rating = null),
            price(services = 1, min = 149_999L, median = 149_999L),
        )

        val result = service().summary(citySlug = null, category = null)

        assertEquals(1499, result.priceFromRubles)
        assertEquals(1499, result.priceMedianRubles)
    }

    // ── zero supply is honest, not a 404 ──────────────────────────────────────

    @Test
    fun `zero supply returns an explicit empty shape rather than throwing`() {
        stub(
            supply(masters = 0, reviews = 0, rating = null),
            price(services = 0, min = null, median = null),
        )

        val result = service().summary(citySlug = "sochi", category = ServiceCategory.TATTOO)

        assertEquals(0, result.masterCount)
        assertEquals(0, result.serviceCount)
        assertEquals(0, result.reviewCount)
        assertNull(result.priceFromRubles)
        assertNull(result.priceMedianRubles)
        assertNull(result.avgRating)
        assertTrue(result.topServices.isEmpty())
        assertFalse(result.hasSupply)
        // The scope itself still echoes back so the landing can render its H1.
        assertEquals("sochi", result.city?.slug)
        assertEquals("TATTOO", result.category?.id)
    }

    @Test
    fun `hasSupply flips true as soon as one master is in scope`() {
        stub(
            supply(masters = 1, reviews = 0, rating = null),
            price(services = 0, min = null, median = null),
        )

        assertTrue(service().summary("moscow", null).hasSupply)
    }

    // ── scope resolution ──────────────────────────────────────────────────────

    @Test
    fun `city slug is translated to the stored city name before hitting SQL`() {
        stub(
            supply(masters = 3, reviews = 0, rating = null),
            price(services = 5, min = 100_000L, median = 100_000L),
        )

        service().summary(citySlug = "moscow", category = ServiceCategory.MANICURE)

        // master_profiles.city stores the Russian display name, not the URL slug.
        verify(repository).aggregateSupply(eq("Москва"), eq("MANICURE"), eq(false))
        verify(repository).aggregatePrices(eq("Москва"), eq("MANICURE"), eq(false))
    }

    @Test
    fun `null scope means nationwide and all categories`() {
        stub(
            supply(masters = 40, reviews = 10, rating = BigDecimal("5.00")),
            price(services = 90, min = 50_000L, median = 100_000L),
        )

        val result = service().summary(citySlug = null, category = null)

        verify(repository).aggregateSupply(eq(null), eq(null), eq(false))
        assertNull(result.city)
        assertNull(result.category)
    }

    @Test
    fun `unknown city slug is a 404 - only real registry cities get a landing`() {
        assertThrows<NotFoundException> { service().summary("atlantis", null) }
    }

    @Test
    fun `tax gate flag is forwarded so the aggregate matches the catalog it advertises`() {
        stub(
            supply(masters = 2, reviews = 0, rating = null),
            price(services = 2, min = 100_000L, median = 100_000L),
        )

        service(requireTax = true).summary("moscow", null)

        verify(repository).aggregateSupply(eq("Москва"), eq(null), eq(true))
    }

    // ── review signal ─────────────────────────────────────────────────────────

    @Test
    fun `average rating is rounded to one decimal for display`() {
        stub(
            supply(masters = 5, reviews = 100, rating = BigDecimal("4.6549")),
            price(services = 5, min = 100_000L, median = 100_000L),
        )

        assertEquals(4.7, service().summary("moscow", null).avgRating)
    }

    @Test
    fun `no reviews means null rating - never a fabricated zero`() {
        stub(
            supply(masters = 5, reviews = 0, rating = null),
            price(services = 5, min = 100_000L, median = 100_000L),
        )

        val result = service().summary("moscow", null)

        assertNull(result.avgRating)
        assertEquals(0, result.reviewCount)
    }

    // ── sub-services ──────────────────────────────────────────────────────────

    @Test
    fun `top services carry their own supply count and entry price`() {
        stub(
            supply(masters = 9, reviews = 0, rating = null),
            price(services = 20, min = 100_000L, median = 200_000L),
            listOf(
                topService("Маникюр с покрытием", 7, 250_000L),
                topService("Снятие покрытия", 4, null),
            ),
        )

        val top = service().summary("moscow", ServiceCategory.MANICURE).topServices

        assertEquals(listOf("Маникюр с покрытием", "Снятие покрытия"), top.map { it.name })
        assertEquals(listOf(7, 4), top.map { it.masterCount })
        assertEquals(listOf(2500, null), top.map { it.priceFromRubles })
    }

    @Test
    fun `top services are bounded so a landing cannot be used to dump the catalog`() {
        stub(
            supply(masters = 9, reviews = 0, rating = null),
            price(services = 20, min = 100_000L, median = 200_000L),
        )

        service().summary("moscow", null)

        verify(repository).topServices(eq("Москва"), eq(null), eq(false), eq(LandingAggregateService.TOP_SERVICES_LIMIT))
    }

    // ── completed-bookings counter ────────────────────────────────────────────

    @Test
    fun `completed bookings ride the same scope as every other figure`() {
        stub(
            supply(masters = 12, reviews = 40, rating = BigDecimal("4.80")),
            price(services = 30, min = 100_000L, median = 200_000L),
            completedBookings = 418L,
        )

        val result = service(requireTax = true).summary("moscow", ServiceCategory.MANICURE)

        assertEquals(418, result.completedBookingCount)
        verify(repository).countCompletedBookings(eq("Москва"), eq("MANICURE"), eq(true), any())
    }

    @Test
    fun `the window handed to SQL is the declared rolling window, not all time`() {
        stub(
            supply(masters = 12, reviews = 0, rating = null),
            price(services = 30, min = 100_000L, median = 200_000L),
        )

        val since = argumentCaptor<Instant>()
        service().summary(null, null)
        verify(repository).countCompletedBookings(anyOrNull(), anyOrNull(), any(), since.capture())

        val elapsedDays = Duration.between(since.firstValue, Instant.now()).toDays()
        assertEquals(LandingAggregateService.COMPLETED_BOOKINGS_WINDOW_DAYS, elapsedDays)
    }

    // Privacy: below the floor the count IS one identifiable master's workload.
    @Test
    fun `a scope too thin to anonymise reports null instead of one master's volume`() {
        stub(
            supply(masters = LandingAggregateService.MIN_MASTERS_FOR_BOOKING_COUNT - 1L, reviews = 0, rating = null),
            price(services = 4, min = 100_000L, median = 100_000L),
            completedBookings = 73L,
        )

        val result = service().summary("sochi", ServiceCategory.TATTOO)

        assertNull(result.completedBookingCount)
        // Not merely hidden in the DTO — the query is never issued.
        verify(repository, never()).countCompletedBookings(anyOrNull(), anyOrNull(), any(), any())
    }

    @Test
    fun `the floor is inclusive - the smallest anonymisable scope still publishes`() {
        stub(
            supply(masters = LandingAggregateService.MIN_MASTERS_FOR_BOOKING_COUNT.toLong(), reviews = 0, rating = null),
            price(services = 4, min = 100_000L, median = 100_000L),
            completedBookings = 9L,
        )

        assertEquals(9, service().summary("moscow", null).completedBookingCount)
    }

    // An honest zero is publishable; a fabricated or rounded-up one is not.
    @Test
    fun `a wide scope with no completed visits publishes zero, not null and not a guess`() {
        stub(
            supply(masters = 40, reviews = 0, rating = null),
            price(services = 100, min = 100_000L, median = 100_000L),
            completedBookings = 0L,
        )

        assertEquals(0, service().summary("moscow", null).completedBookingCount)
    }

    @Test
    fun `zero supply skips the bookings query entirely`() {
        stub(
            supply(masters = 0, reviews = 0, rating = null),
            price(services = 0, min = null, median = null),
        )

        assertNull(service().summary("sochi", null).completedBookingCount)
        verify(repository, never()).countCompletedBookings(anyOrNull(), anyOrNull(), any(), any())
    }
}
