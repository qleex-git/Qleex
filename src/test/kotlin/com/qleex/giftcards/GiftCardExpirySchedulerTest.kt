package com.qleex.giftcards

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.giftcards.entity.GiftCard
import com.qleex.giftcards.enums.GiftCardStatus
import com.qleex.giftcards.repository.GiftCardRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GiftCardExpirySchedulerTest {

    @Mock lateinit var giftCardRepository: GiftCardRepository
    @Mock lateinit var executor: ScheduledJobExecutor

    private val fixedNow = Instant.parse("2026-03-22T03:00:00Z")
    private val clock = Clock.fixed(fixedNow, ZoneId.of("UTC"))

    private lateinit var scheduler: GiftCardExpiryScheduler

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val cardId = UUID.fromString("00000000-0000-0000-0000-000000000100")
    private val clientUser = testUser(id = userId, role = Role.CLIENT)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = GiftCardExpiryScheduler(giftCardRepository, executor, clock)
    }

    @Test
    fun `expireCards marks expired ACTIVE cards`() {
        val card = GiftCard(
            code = "QLEEX-ABCD-EFGH",
            purchaser = clientUser,
            amountKopecks = 300000,
            balanceKopecks = 300000,
            status = GiftCardStatus.ACTIVE,
            expiresAt = fixedNow.minus(Duration.ofDays(1)),
        )
        setId(card, cardId)

        whenever(giftCardRepository.findExpired(any(), any())).thenReturn(listOf(card))
        whenever(giftCardRepository.saveAll(any<List<GiftCard>>())).thenAnswer { it.getArgument<List<GiftCard>>(0) }

        scheduler.expireCards()

        assertEquals(GiftCardStatus.EXPIRED, card.status)
        verify(giftCardRepository).saveAll(listOf(card))
    }

    @Test
    fun `expireCards marks expired PARTIALLY_USED cards`() {
        val card = GiftCard(
            code = "QLEEX-WXYZ-1234",
            purchaser = clientUser,
            amountKopecks = 300000,
            balanceKopecks = 100000,
            status = GiftCardStatus.PARTIALLY_USED,
            expiresAt = fixedNow.minus(Duration.ofHours(1)),
        )
        setId(card, cardId)

        whenever(giftCardRepository.findExpired(any(), any())).thenReturn(listOf(card))
        whenever(giftCardRepository.saveAll(any<List<GiftCard>>())).thenAnswer { it.getArgument<List<GiftCard>>(0) }

        scheduler.expireCards()

        assertEquals(GiftCardStatus.EXPIRED, card.status)
    }

    @Test
    fun `expireCards does nothing when no expired cards`() {
        whenever(giftCardRepository.findExpired(any(), any())).thenReturn(emptyList())

        scheduler.expireCards()

        verify(giftCardRepository, never()).saveAll(any<List<GiftCard>>())
    }

    @Test
    fun `expireCards skips when lock not acquired`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        scheduler.expireCards()

        verify(giftCardRepository, never()).findExpired(any(), any())
    }
}
