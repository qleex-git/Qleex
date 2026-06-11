package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.contact.PiiMasker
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
        // profile columns: name, role, status, created_at, last_login_at, phone, email
        val profile = rows(listOf(arrayOf<Any?>("Анна", "CLIENT", "ACTIVE", memberSince, null, "+79991234567", "anna@example.com")))
        val zero = scalar(0L)
        val lastBooking = rows(listOf(arrayOf<Any?>(null)))
        val emptyList0 = rows(emptyList())

        // Ordered: profile, 4 lifetime scalars, lastBookingAt (rows), 8 period scalars,
        // timeline (rows), topMasters (rows).
        whenever(em.createNativeQuery(any<String>())).thenReturn(
            profile,       // profile
            zero, zero, zero, zero, // lifetimeBookings, lifetimeCompleted, lifetimeSpent, uniqueMasters
            lastBooking,   // lastBookingAt
            zero, zero, zero, zero, zero, zero, zero, zero, // total, prev, completed, cxClient, cxMaster, cxSystem, noShow, spent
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
        // Contacts masked to the canonical PiiMasker form (not raw, not null).
        assertEquals(PiiMasker.maskPhone("+79991234567"), dto.phoneMasked)
        assertEquals(PiiMasker.maskEmail("anna@example.com"), dto.emailMasked)
    }

    @Test
    fun `coerces java sql Timestamp created_at to Instant`() {
        val ts = java.sql.Timestamp.from(Instant.parse("2024-03-04T05:06:07Z"))
        val profile = rows(listOf(arrayOf<Any?>(null, "CLIENT", "ACTIVE", ts, null, null, null)))
        val zero = scalar(0L)
        val lastBooking = rows(listOf(arrayOf<Any?>(null)))
        val emptyList0 = rows(emptyList())
        whenever(em.createNativeQuery(any<String>())).thenReturn(
            profile, zero, zero, zero, zero, lastBooking,
            zero, zero, zero, zero, zero, zero, zero, zero, emptyList0, emptyList0,
        )

        val dto = queries.getPerClientAnalytics(userId, period)

        assertEquals(Instant.parse("2024-03-04T05:06:07Z"), dto.memberSince)
        assertNull(dto.phoneMasked)
    }
}
