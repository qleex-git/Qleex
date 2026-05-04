package com.qleex.analytics.catalog

import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class EventQualityMetricsTest {

    @Mock lateinit var em: EntityManager

    @Mock lateinit var query: Query

    private lateinit var metrics: EventQualityMetrics

    @BeforeEach
    fun setUp() {
        metrics = EventQualityMetrics(em)
        whenever(em.createNativeQuery(any<String>())).thenReturn(query)
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        // W12.E #3: per-event JSONB missing-prop queries call singleResult.
        // Tests don't exercise the missing-prop path; default to 0 so the
        // count loop is a no-op for assertions about totals/coverage.
        whenever(query.singleResult).thenReturn(0L)
    }

    private fun mockEventCounts(vararg counts: Pair<String, Long>) {
        @Suppress("UNCHECKED_CAST")
        whenever(query.resultList).thenReturn(
            counts.map { arrayOf(it.first as Any?, it.second as Any?) } as List<Any?>
        )
    }

    @Test
    fun `returns correct total event count`() {
        mockEventCounts("auth_success" to 100L, "booking_started" to 50L)

        val result = metrics.getQuality()

        assertEquals(150L, result.totalEvents)
    }

    @Test
    fun `calculates unknown rate from events not in catalog`() {
        mockEventCounts("auth_success" to 90L, "totally_unknown" to 10L)

        val result = metrics.getQuality()

        assertEquals(10.0, result.globalUnknownRate)
    }

    @Test
    fun `category coverage counts observed events`() {
        mockEventCounts("auth_success" to 5L, "auth_failed" to 3L)

        val result = metrics.getQuality()

        val authCategory = result.perCategory.find { it.category == "AUTH" }
        assertNotNull(authCategory)
        assertTrue(authCategory!!.observed >= 2)
    }

    @Test
    fun `search readiness false when required event missing`() {
        mockEventCounts("search_performed" to 10L)
        // search_result_clicked and search_no_results missing

        val result = metrics.getQuality()

        assertFalse(result.searchReadiness.ready)
        assertFalse(result.searchReadiness.requiredEventsPresent)
    }

    @Test
    fun `search readiness true when all required events present`() {
        mockEventCounts(
            "search_performed" to 100L,
            "search_result_clicked" to 50L,
            "search_no_results" to 10L,
        )

        val result = metrics.getQuality()

        assertTrue(result.searchReadiness.requiredEventsPresent)
        assertTrue(result.searchReadiness.ready)
    }
}
