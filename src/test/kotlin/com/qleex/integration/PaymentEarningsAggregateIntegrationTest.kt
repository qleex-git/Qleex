package com.qleex.integration

import com.qleex.payments.repository.PaymentRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID

/**
 * M3 — validates the earnings SUM aggregate against real Postgres. The unit tests
 * (PaymentServiceTest) mock this projection, so they can't catch a malformed JPQL, a
 * broken interface-projection alias→getter mapping, or a COALESCE that returns null on an
 * empty window. This test exercises all three: the query must parse, execute, and return a
 * non-null 0/0 projection when there are no captured deposits.
 */
class PaymentEarningsAggregateIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var paymentRepository: PaymentRepository

    @Test
    fun `sumCapturedDepositSettlement returns non-null zeros on an empty window`() {
        val result = paymentRepository.sumCapturedDepositSettlement(
            UUID.randomUUID(),
            Instant.parse("2026-01-01T00:00:00Z"),
            Instant.parse("2026-02-01T00:00:00Z"),
        )

        // COALESCE(SUM(...), 0L) must yield a mapped projection, not null / not an NPE.
        assertEquals(0L, result.getFeeKopecks())
        assertEquals(0L, result.getPayoutKopecks())
    }
}
