package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.common.exception.NotFoundException
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.Instant
import java.util.UUID

class PerClientQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var queries: PerClientQueries
    private val period = AnalyticsPeriod.lastNDays(30)
    private val userId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        em = mock()
        queries = PerClientQueries(em)
    }

    private fun scalar(result: Any?): Query {
        val q = mock<Query>()
        whenever(q.setParameter(any<Int>(), any())).thenReturn(q)
        whenever(q.singleResult).thenReturn(result)
        return q
    }

    private fun rows(result: List<Array<Any?>>): Query {
        val q = mock<Query>()
        whenever(q.setParameter(any<Int>(), any())).thenReturn(q)
        whenever(q.resultList).thenReturn(result)
        return q
    }

    @Test
    fun `throws NotFound when user missing`() {
        val emptyProfile = rows(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(emptyProfile)
        assertThrows(NotFoundException::class.java) { queries.getPerClientAnalytics(userId, period) }
    }

    @Test
    fun `assembles zero-stats dto with masked contacts`() {
        val memberSince = Instant.parse("2025-01-01T00:00:00Z")
        val profile = rows(listOf(arrayOf<Any?>("Анна", "+79991234567", "anna@example.com", "CLIENT", "ACTIVE", memberSince, null)))
        val zero = scalar(0L)
        val lastBooking = rows(listOf(arrayOf<Any?>(null)))
        val emptyList0 = rows(emptyList())

        // Ordered: profile, 4 lifetime scalars, lastBookingAt (rows), 7 period scalars,
        // timeline (rows), topMasters (rows).
        whenever(em.createNativeQuery(any<String>())).thenReturn(
            profile,       // profile
            zero, zero, zero, zero, // lifetimeBookings, lifetimeCompleted, lifetimeSpent, uniqueMasters
            lastBooking,   // lastBookingAt
            zero, zero, zero, zero, zero, zero, zero, // total, prevTotal, completed, cancelledClient, cancelledMaster, noShow, spentInPeriod
            emptyList0,    // timeline
            emptyList0,    // topMasters
        )

        val dto = queries.getPerClientAnalytics(userId, period)

        assertEquals(userId, dto.userId)
        assertEquals("Анна", dto.name)
        assertEquals("CLIENT", dto.role)
        assertEquals("ACTIVE", dto.status)
        assertEquals(memberSince, dto.memberSince)
        assertNull(dto.lastBookingAt)
        assertEquals(0L, dto.lifetimeSpentKopecks)
        assertEquals(0L, dto.spentInPeriodKopecks)
        assertTrue(dto.topMasters.isEmpty())
        assertTrue(dto.bookingTimeline.isNotEmpty(), "zero-filled timeline covers the period")
        // Contacts masked, not raw.
        assertNotEquals("+79991234567", dto.phoneMasked)
        assertNotEquals("anna@example.com", dto.emailMasked)
    }
}
