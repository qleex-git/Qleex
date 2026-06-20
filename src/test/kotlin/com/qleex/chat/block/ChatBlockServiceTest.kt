package com.qleex.chat.block

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ChatBlockServiceTest {

    @Mock lateinit var repository: ChatBlockRepository

    private val clock = Clock.fixed(Instant.parse("2025-06-01T08:00:00Z"), ZoneOffset.UTC)
    private fun service() = ChatBlockService(repository, clock, SimpleMeterRegistry())

    private val a = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val b = UUID.fromString("00000000-0000-0000-0000-0000000000b1")

    @Test
    fun `isBlockedBetween delegates to the either-direction query`() {
        whenever(repository.existsBetween(a, b)).thenReturn(true)
        assertTrue(service().isBlockedBetween(a, b))
    }

    @Test
    fun `block saves once and is idempotent`() {
        whenever(repository.findByBlockerIdAndTargetId(a, b)).thenReturn(null)
        service().block(a, b)
        verify(repository).save(any<ChatBlock>())
    }

    @Test
    fun `block is a no-op when already blocked`() {
        whenever(repository.findByBlockerIdAndTargetId(a, b)).thenReturn(ChatBlock(a, b))
        service().block(a, b)
        verify(repository, never()).save(any<ChatBlock>())
    }

    @Test
    fun `block ignores self-block`() {
        service().block(a, a)
        verify(repository, never()).save(any<ChatBlock>())
    }

    @Test
    fun `blockedPeerIds returns the set`() {
        whenever(repository.blockedPeerIds(a)).thenReturn(listOf(b, b))
        assertEquals(setOf(b), service().blockedPeerIds(a))
    }

    @Test
    fun `unblock deletes when present`() {
        val row = ChatBlock(a, b)
        whenever(repository.findByBlockerIdAndTargetId(a, b)).thenReturn(row)
        service().unblock(a, b)
        verify(repository).delete(eq(row))
    }
}
