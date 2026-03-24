package com.qleex.giftcards

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GiftCardExpirySchedulerTest {

    @Mock lateinit var giftCardService: GiftCardService
    @Mock lateinit var executor: ScheduledJobExecutor

    private lateinit var scheduler: GiftCardExpiryScheduler

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = GiftCardExpiryScheduler(giftCardService, executor)
    }

    @Test
    fun `expireCards delegates to service`() {
        whenever(giftCardService.expireCards()).thenReturn(3)

        scheduler.expireCards()

        verify(giftCardService).expireCards()
    }

    @Test
    fun `expireCards does nothing when service returns zero`() {
        whenever(giftCardService.expireCards()).thenReturn(0)

        scheduler.expireCards()

        verify(giftCardService).expireCards()
    }

    @Test
    fun `expireCards skips when lock not acquired`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        scheduler.expireCards()

        verify(giftCardService, never()).expireCards()
    }
}
