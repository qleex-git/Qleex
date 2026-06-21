package com.qleex.waitlist

import com.qleex.clientnotes.ClientCrmAssembler
import com.qleex.clientnotes.ClientCrmSlim
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.users.entity.User
import com.qleex.waitlist.entity.WaitlistEntry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Batch 4 #12 Инкр.1 — loyalty-ранжирование waitlist-предложения (раньше строго FIFO).
 */
class WaitlistRankingServiceTest {

    private val crmAssembler: ClientCrmAssembler = mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.parse("2026-06-22T10:00:00Z"), ZoneOffset.UTC)
    private val service = WaitlistRankingService(crmAssembler, meterRegistry, clock)

    private val masterId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")

    private fun entry(clientId: UUID, joinedAt: Instant): WaitlistEntry {
        val user: User = mock { on { id } doReturn clientId }
        return mock {
            on { client } doReturn user
            on { createdAt } doReturn joinedAt
        }
    }

    private fun slim(segment: ClientSegment, visits: Int, rating: Int?) = ClientCrmSlim(
        segment = segment, alert = null, tags = emptyList(),
        internalRating = rating, lastVisitNotes = null, totalVisits = visits,
    )

    private fun stubClient(clientId: UUID, slim: ClientCrmSlim) {
        whenever(crmAssembler.assembleSlim(eq(masterId), eq(clientId), anyOrNull(), any())).thenReturn(slim)
    }

    @Test
    fun `loyal client outranks an older FIFO returning client`() {
        val loyalId = UUID.fromString("00000000-0000-0000-0000-0000000000b1")
        val returningId = UUID.fromString("00000000-0000-0000-0000-0000000000b2")
        // The RETURNING client joined FIRST — pure FIFO would pick it. Loyalty must override.
        val returning = entry(returningId, Instant.parse("2026-06-22T08:00:00Z"))
        val loyal = entry(loyalId, Instant.parse("2026-06-22T09:00:00Z"))
        stubClient(returningId, slim(ClientSegment.RETURNING, 2, null))
        stubClient(loyalId, slim(ClientSegment.LOYAL, 8, 5))

        val ranked = service.rank(masterId, listOf(returning, loyal))

        assertEquals(loyal, ranked.first(), "Loyal client must be offered first despite joining later")
    }

    @Test
    fun `equal loyalty falls back to FIFO (oldest first)`() {
        val aId = UUID.fromString("00000000-0000-0000-0000-0000000000c1")
        val bId = UUID.fromString("00000000-0000-0000-0000-0000000000c2")
        val older = entry(aId, Instant.parse("2026-06-22T08:00:00Z"))
        val newer = entry(bId, Instant.parse("2026-06-22T09:00:00Z"))
        stubClient(aId, slim(ClientSegment.RETURNING, 2, 3))
        stubClient(bId, slim(ClientSegment.RETURNING, 2, 3))

        // Pass newer first to prove the sort (not input order) decides the tie.
        val ranked = service.rank(masterId, listOf(newer, older))

        assertEquals(older, ranked.first(), "Equal score must break by oldest createdAt")
    }

    @Test
    fun `single candidate is returned without touching the CRM`() {
        val only = entry(UUID.randomUUID(), Instant.parse("2026-06-22T08:00:00Z"))
        val ranked = service.rank(masterId, listOf(only))
        assertEquals(listOf(only), ranked)
        verify(crmAssembler, never()).assembleSlim(any(), any(), anyOrNull(), any())
    }

    @Test
    fun `emits offer_rank metric tagged by the winning segment`() {
        val loyalId = UUID.fromString("00000000-0000-0000-0000-0000000000d1")
        val newId = UUID.fromString("00000000-0000-0000-0000-0000000000d2")
        stubClient(loyalId, slim(ClientSegment.LOYAL, 10, 5))
        stubClient(newId, slim(ClientSegment.NEW, 0, null))

        service.rank(
            masterId,
            listOf(
                entry(newId, Instant.parse("2026-06-22T08:00:00Z")),
                entry(loyalId, Instant.parse("2026-06-22T09:00:00Z")),
            ),
        )

        assertEquals(1.0, meterRegistry.counter("waitlist.offer_rank", "segment", "LOYAL").count())
    }
}
