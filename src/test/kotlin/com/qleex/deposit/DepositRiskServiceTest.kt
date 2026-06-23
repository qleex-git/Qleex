package com.qleex.deposit

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class DepositRiskServiceTest {

    private val bookingRepository: BookingRepository = mock()
    private val clock = Clock.fixed(Instant.parse("2026-06-22T10:00:00Z"), ZoneOffset.UTC)
    private val clientId = UUID.fromString("00000000-0000-0000-0000-0000000000c1")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-0000000000c2")
    private val startsAt = Instant.parse("2026-07-01T10:00:00Z")

    private fun service(props: DepositRiskProperties = DepositRiskProperties(enabled = true)) =
        DepositRiskService(bookingRepository, props, clock)

    private fun stub(noShows: Long, lateCancels: Long, completedWithMaster: Long) {
        whenever(bookingRepository.countNoShowsByClientSince(eq(clientId), any())).thenReturn(noShows)
        whenever(bookingRepository.countLateCancellationsByClientSince(eq(clientId), any())).thenReturn(lateCancels)
        whenever(
            bookingRepository.countByClientIdAndMasterIdAndStatus(eq(clientId), eq(masterId), eq(BookingStatus.COMPLETED)),
        ).thenReturn(completedWithMaster)
    }

    @Test
    fun `disabled feature returns null without touching the DB`() {
        val result = service(DepositRiskProperties(enabled = false)).evaluate(clientId, masterId, startsAt)
        assertNull(result)
        verifyNoInteractions(bookingRepository)
    }

    @Test
    fun `repeated no-shows are HIGH risk with the high deposit — even for a regular`() {
        stub(noShows = 2, lateCancels = 0, completedWithMaster = 10)
        val d = service().evaluate(clientId, masterId, startsAt)!!
        assertEquals(DepositRiskLevel.HIGH, d.riskLevel)
        assertEquals(50, d.recommendedDepositPercent)
        assertTrue(d.depositRequired)
        // the raw counts behind the decision are surfaced for the master-facing signal
        assertEquals(2, d.noShowCount)
        assertEquals(0, d.lateCancelCount)
    }

    @Test
    fun `repeated late-cancels are HIGH risk`() {
        stub(noShows = 0, lateCancels = 3, completedWithMaster = 0)
        assertEquals(DepositRiskLevel.HIGH, service().evaluate(clientId, masterId, startsAt)!!.riskLevel)
    }

    @Test
    fun `proven regular with clean history pays nothing (LOW)`() {
        stub(noShows = 0, lateCancels = 0, completedWithMaster = 3) // >= trustedRegularThreshold
        val d = service().evaluate(clientId, masterId, startsAt)!!
        assertEquals(DepositRiskLevel.LOW, d.riskLevel)
        assertEquals(0, d.recommendedDepositPercent)
        assertFalse(d.depositRequired)
    }

    @Test
    fun `one no-show below the high threshold is MEDIUM with the base deposit`() {
        stub(noShows = 1, lateCancels = 0, completedWithMaster = 1)
        val d = service().evaluate(clientId, masterId, startsAt)!!
        assertEquals(DepositRiskLevel.MEDIUM, d.riskLevel)
        assertEquals(20, d.recommendedDepositPercent)
        assertTrue(d.depositRequired)
    }

    @Test
    fun `cold-start stranger is MEDIUM with the new-to-master percent (default 0 = optional)`() {
        stub(noShows = 0, lateCancels = 0, completedWithMaster = 0)
        val d = service().evaluate(clientId, masterId, startsAt)!!
        assertEquals(DepositRiskLevel.MEDIUM, d.riskLevel)
        assertEquals(0, d.recommendedDepositPercent)
        assertFalse(d.depositRequired) // default newToMasterDepositPercent=0 → no forced deposit
    }

    @Test
    fun `returning client with clean history pays nothing (LOW)`() {
        stub(noShows = 0, lateCancels = 0, completedWithMaster = 1) // returning, below trusted-regular
        val d = service().evaluate(clientId, masterId, startsAt)!!
        assertEquals(DepositRiskLevel.LOW, d.riskLevel)
        assertEquals(0, d.recommendedDepositPercent)
    }

    @Test
    fun `a proven regular's single old slip is forgiven (LOW, no deposit)`() {
        // 1 no-show (below the HIGH threshold) but a loyalty-proven regular → LOW, not MEDIUM.
        stub(noShows = 1, lateCancels = 0, completedWithMaster = 3)
        val d = service().evaluate(clientId, masterId, startsAt)!!
        assertEquals(DepositRiskLevel.LOW, d.riskLevel)
        assertEquals(0, d.recommendedDepositPercent)
        assertFalse(d.depositRequired)
    }

    @Test
    fun `cold-start uses a configured new-to-master deposit when set`() {
        stub(noShows = 0, lateCancels = 0, completedWithMaster = 0)
        val d = service(DepositRiskProperties(enabled = true, newToMasterDepositPercent = 15))
            .evaluate(clientId, masterId, startsAt)!!
        assertEquals(DepositRiskLevel.MEDIUM, d.riskLevel)
        assertEquals(15, d.recommendedDepositPercent)
        assertTrue(d.depositRequired)
    }
}
