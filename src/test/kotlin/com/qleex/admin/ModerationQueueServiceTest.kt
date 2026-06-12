package com.qleex.admin

import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.Instant

class ModerationQueueServiceTest {

    private val em: EntityManager = mock()
    private val abuseReportService: com.qleex.trust.AbuseReportService = mock {
        on { openCount() } doReturn 7L
    }
    private val service = ModerationQueueService(em, abuseReportService)

    private fun scalar(result: Any?): Query {
        val q = mock<Query>()
        whenever(q.singleResult).thenReturn(result)
        return q
    }

    @Test
    fun `aggregates portfolio + review backlog and coerces timestamps`() {
        val oldest = java.sql.Timestamp.from(Instant.parse("2025-05-01T00:00:00Z"))
        val portfolioRow = arrayOf<Any?>(3L, 1L, oldest)
        val reviewRow = arrayOf<Any?>(2L, null)
        val pq = scalar(portfolioRow)
        val rq = scalar(reviewRow)
        whenever(em.createNativeQuery(any<String>())).thenReturn(pq, rq)

        val dto = service.getQueue()

        assertEquals(3L, dto.portfolioPending)
        assertEquals(1L, dto.portfolioRejected)
        assertEquals(Instant.parse("2025-05-01T00:00:00Z"), dto.portfolioOldestPendingAt)
        assertEquals(2L, dto.reviewsPending)
        assertNull(dto.reviewsOldestPendingAt)
    }
}
