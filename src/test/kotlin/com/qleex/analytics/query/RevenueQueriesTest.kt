package com.qleex.analytics.query

import com.qleex.analytics.AnalyticsPeriod
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*

/**
 * Encodes the money-model invariants as tests (guardrails fail CI if violated):
 * - offline (no captured payments) → booking-derived revenue is real, commission=0, net=gross,
 *   paidOut/pending = real 0 (not null);
 * - netBooked = gross - discounts - giftCards (pure booking-side, never mixes payment fields);
 * - booking ("по броням") and payment ("по платежам") numbers stay in separate fields.
 */
class RevenueQueriesTest {

    private lateinit var em: EntityManager
    private lateinit var money: MoneyAggregation
    private lateinit var booking: BookingRevenueQueries
    private lateinit var payout: PayoutAnalyticsQueries
    private lateinit var queries: RevenueQueries

    private val period = AnalyticsPeriod.lastNDays(7)

    @BeforeEach
    fun setUp() {
        em = mock()
        money = mock()
        booking = mock()
        payout = mock()
        queries = RevenueQueries(em, money, booking, payout)

        // RevenueQueries runs two native queries directly (paymentByMaster + topMasters).
        val emptyQuery = mock<Query>()
        whenever(emptyQuery.setParameter(any<Int>(), any())).thenReturn(emptyQuery)
        whenever(emptyQuery.resultList).thenReturn(emptyList<Any>())
        whenever(em.createNativeQuery(any<String>())).thenReturn(emptyQuery)
    }

    @Test
    fun `offline — booking revenue real, commission zero, payouts real zero`() {
        // No payments captured → all payment-settlement metrics are 0.
        whenever(money.gmvKopecks(any())).thenReturn(0L)
        whenever(money.platformFeesKopecks(any())).thenReturn(0L)
        whenever(money.refundsKopecks(any())).thenReturn(0L)
        whenever(money.netRevenueKopecks(any())).thenReturn(0L)
        whenever(money.paymentCount(any())).thenReturn(0L)
        whenever(money.avgTransactionKopecks(any())).thenReturn(0L)
        whenever(money.revenueByDay(any())).thenReturn(emptyList())

        // Booking-derived revenue is present and real.
        whenever(booking.grossKopecks(any())).thenReturn(300_000L)
        whenever(booking.discountsKopecks(any())).thenReturn(50_000L)
        whenever(booking.giftCardsKopecks(any())).thenReturn(20_000L)
        whenever(booking.bookedPipelineKopecks()).thenReturn(100_000L)
        whenever(booking.noShowLostGrossKopecks(any())).thenReturn(40_000L)
        whenever(booking.noShowCount(any())).thenReturn(2L)
        whenever(booking.grossByDay(any())).thenReturn(emptyList())

        // No payout rows → real 0, NOT computed as net - paidOut.
        whenever(payout.paidOutKopecks(any())).thenReturn(0L)
        whenever(payout.pendingPayoutKopecks()).thenReturn(0L)

        val dto = queries.getRevenueDashboard(period)

        assertEquals(300_000L, dto.masterRevenueGrossKopecks)
        assertEquals(0L, dto.platformCommissionKopecks)
        assertEquals(300_000L, dto.masterNetKopecks, "commission not charged → net == gross")
        assertEquals(230_000L, dto.netBookedKopecks, "gross - discounts - giftCards")
        assertEquals(100_000L, dto.bookedPipelineKopecks)
        assertEquals(40_000L, dto.noShowLostGrossKopecks)
        assertEquals(2L, dto.noShowCount)
        // Payouts are real 0, not null.
        assertEquals(0L, dto.masterPaidOutKopecks)
        assertEquals(0L, dto.masterPendingPayoutKopecks)
        // Payment-settlement stays separate and is 0 offline.
        assertEquals(0L, dto.gmvKopecks)
    }

    @Test
    fun `commission never exceeds revenue`() {
        whenever(money.gmvKopecks(any())).thenReturn(0L)
        whenever(money.platformFeesKopecks(any())).thenReturn(0L)
        whenever(money.refundsKopecks(any())).thenReturn(0L)
        whenever(money.netRevenueKopecks(any())).thenReturn(0L)
        whenever(money.paymentCount(any())).thenReturn(0L)
        whenever(money.avgTransactionKopecks(any())).thenReturn(0L)
        whenever(money.revenueByDay(any())).thenReturn(emptyList())
        whenever(booking.grossKopecks(any())).thenReturn(123_456L)
        whenever(booking.discountsKopecks(any())).thenReturn(0L)
        whenever(booking.giftCardsKopecks(any())).thenReturn(0L)
        whenever(booking.bookedPipelineKopecks()).thenReturn(0L)
        whenever(booking.noShowLostGrossKopecks(any())).thenReturn(0L)
        whenever(booking.noShowCount(any())).thenReturn(0L)
        whenever(booking.grossByDay(any())).thenReturn(emptyList())
        whenever(payout.paidOutKopecks(any())).thenReturn(0L)
        whenever(payout.pendingPayoutKopecks()).thenReturn(0L)

        val dto = queries.getRevenueDashboard(period)

        assertTrue(dto.platformCommissionKopecks <= dto.masterRevenueGrossKopecks)
    }

    @Test
    fun `online — booking and payment numbers stay in separate fields`() {
        // Payments present.
        whenever(money.gmvKopecks(any())).thenReturn(500_000L)
        whenever(money.platformFeesKopecks(any())).thenReturn(25_000L)
        whenever(money.refundsKopecks(any())).thenReturn(10_000L)
        whenever(money.netRevenueKopecks(any())).thenReturn(15_000L)
        whenever(money.paymentCount(any())).thenReturn(8L)
        whenever(money.avgTransactionKopecks(any())).thenReturn(62_500L)
        whenever(money.revenueByDay(any())).thenReturn(emptyList())
        // Bookings present (different number — must not be conflated with GMV).
        whenever(booking.grossKopecks(any())).thenReturn(480_000L)
        whenever(booking.discountsKopecks(any())).thenReturn(0L)
        whenever(booking.giftCardsKopecks(any())).thenReturn(0L)
        whenever(booking.bookedPipelineKopecks()).thenReturn(0L)
        whenever(booking.noShowLostGrossKopecks(any())).thenReturn(0L)
        whenever(booking.noShowCount(any())).thenReturn(0L)
        whenever(booking.grossByDay(any())).thenReturn(emptyList())
        whenever(payout.paidOutKopecks(any())).thenReturn(300_000L)
        whenever(payout.pendingPayoutKopecks()).thenReturn(170_000L)

        val dto = queries.getRevenueDashboard(period)

        assertEquals(500_000L, dto.gmvKopecks, "GMV is payment-derived")
        assertEquals(480_000L, dto.masterRevenueGrossKopecks, "gross is booking-derived, distinct from GMV")
        assertEquals(300_000L, dto.masterPaidOutKopecks)
        assertEquals(170_000L, dto.masterPendingPayoutKopecks)
        assertNotEquals(dto.gmvKopecks, dto.masterRevenueGrossKopecks)
    }
}
