package com.qleex.analytics.query

import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.util.UUID

class ClientSelfStatsQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var queries: ClientSelfStatsQueries

    private val clientId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        em = mock()
        queries = ClientSelfStatsQueries(em)
    }

    private fun mockScalarQuery(result: Any?): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.singleResult).thenReturn(result)
        return query
    }

    private fun mockListQuery(result: List<Any>): Query {
        val query = mock<Query>()
        whenever(query.setParameter(any<Int>(), any())).thenReturn(query)
        whenever(query.resultList).thenReturn(result)
        return query
    }

    @Test
    fun `returns zero stats for user with no data`() {
        // 7 scalar queries (all return 0) + 1 topN query (empty list)
        val zeroQuery = mockScalarQuery(0L)
        val emptyListQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            zeroQuery, // totalBookings
            zeroQuery, // completedBookings
            zeroQuery, // totalSpentKopecks
            zeroQuery, // uniqueMasters
            zeroQuery, // reviewsWritten
            zeroQuery, // favoriteCount
            zeroQuery, // memberSinceDays
            emptyListQuery, // topN (wrapped with LIMIT)
        )

        val result = queries.getMyStats(clientId)

        assertEquals(0L, result.totalBookings)
        assertEquals(0L, result.completedBookings)
        assertEquals(0L, result.totalSpentKopecks)
        assertEquals(0L, result.uniqueMasters)
        assertEquals(0L, result.reviewsWritten)
        assertEquals(0L, result.favoriteCount)
        assertEquals(0L, result.memberSinceDays)
        assertNull(result.topServiceName)
    }

    @Test
    fun `returns correct total spent (CAPTURED only)`() {
        val zeroQuery = mockScalarQuery(0L)
        val spentQuery = mockScalarQuery(150000L)
        val emptyListQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            zeroQuery,    // totalBookings
            zeroQuery,    // completedBookings
            spentQuery,   // totalSpentKopecks = 150000
            zeroQuery,    // uniqueMasters
            zeroQuery,    // reviewsWritten
            zeroQuery,    // favoriteCount
            zeroQuery,    // memberSinceDays
            emptyListQuery, // topN
        )

        val result = queries.getMyStats(clientId)

        assertEquals(150000L, result.totalSpentKopecks)
    }

    @Test
    fun `returns correct favorite count (active only)`() {
        val zeroQuery = mockScalarQuery(0L)
        val favQuery = mockScalarQuery(7L)
        val emptyListQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            zeroQuery,  // totalBookings
            zeroQuery,  // completedBookings
            zeroQuery,  // totalSpentKopecks
            zeroQuery,  // uniqueMasters
            zeroQuery,  // reviewsWritten
            favQuery,   // favoriteCount = 7
            zeroQuery,  // memberSinceDays
            emptyListQuery, // topN
        )

        val result = queries.getMyStats(clientId)

        assertEquals(7L, result.favoriteCount)
    }

    @Test
    fun `returns null top service when no completed bookings`() {
        val zeroQuery = mockScalarQuery(0L)
        val emptyListQuery = mockListQuery(emptyList())

        whenever(em.createNativeQuery(any<String>())).thenReturn(
            zeroQuery,
            zeroQuery,
            zeroQuery,
            zeroQuery,
            zeroQuery,
            zeroQuery,
            zeroQuery,
            emptyListQuery, // topN returns empty
        )

        val result = queries.getMyStats(clientId)

        assertNull(result.topServiceName)
    }
}
