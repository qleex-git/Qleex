package com.qleex.analytics.query

import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*

class TrustSafetyQueriesTest {

    private val em: EntityManager = mock()
    private val queries = TrustSafetyQueries(em)

    private fun scalar(v: Long): Query {
        val q = mock<Query>()
        whenever(q.singleResult).thenReturn(v)
        return q
    }

    @Test
    fun `aggregates trust-safety counts in order`() {
        val q1 = scalar(10); val q2 = scalar(2); val q3 = scalar(1); val q4 = scalar(3)
        val q5 = scalar(4); val q6 = scalar(1); val q7 = scalar(0)
        whenever(em.createNativeQuery(any<String>())).thenReturn(q1, q2, q3, q4, q5, q6, q7)

        val dto = queries.getSnapshot()

        assertEquals(10, dto.trustedDevices)
        assertEquals(2, dto.revokedDevices)
        assertEquals(1, dto.highRiskDevices)
        assertEquals(3, dto.otpBruteForceSignals)
        assertEquals(4, dto.pendingDeletion)
        assertEquals(1, dto.deletedLast30d)
        assertEquals(0, dto.legalWithdrawals)
    }
}
