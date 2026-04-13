package com.qleex.chat

import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.chat.repository.ChatMessageRepository
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant

@ExtendWith(MockitoExtension::class)
class ChatRetentionSchedulerTest {

    @Mock lateinit var messageRepository: ChatMessageRepository

    @Mock lateinit var threadRepository: BookingChatThreadRepository

    @Mock lateinit var executor: ScheduledJobExecutor

    private lateinit var scheduler: ChatRetentionScheduler

    @BeforeEach
    fun setUp() {
        scheduler = ChatRetentionScheduler(messageRepository, threadRepository, executor)
    }

    @Test
    fun `cleanupOldMessages delegates to executor with chat-retention job config`() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            val work = invocation.arguments[1] as () -> Unit
            work()
            JobResult.Completed(Unit, 0L)
        }
        whenever(messageRepository.deleteOlderThanExcludingReported(any())).thenReturn(0)

        scheduler.cleanupOldMessages()

        argumentCaptor<JobConfig>().apply {
            verify(executor).execute<Unit>(capture(), any())
            assertEquals("chat-retention", firstValue.name)
        }
    }

    @Test
    fun `doCleanup deletes messages older than 2 years`() {
        whenever(messageRepository.deleteOlderThanExcludingReported(any())).thenReturn(42)

        scheduler.doCleanup()

        argumentCaptor<Instant>().apply {
            verify(messageRepository).deleteOlderThanExcludingReported(capture())
            // cutoff should be ~730 days ago
            val daysAgo = java.time.Duration.between(firstValue, Instant.now()).toDays()
            assertTrue(daysAgo in 728..732, "expected ~730 days ago, got $daysAgo")
        }
    }

    @Test
    fun `doCleanup is no-op when nothing to delete`() {
        whenever(messageRepository.deleteOlderThanExcludingReported(any())).thenReturn(0)

        scheduler.doCleanup()

        verify(messageRepository).deleteOlderThanExcludingReported(any())
    }
}
