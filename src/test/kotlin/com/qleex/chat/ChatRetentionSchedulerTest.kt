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
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@ExtendWith(MockitoExtension::class)
class ChatRetentionSchedulerTest {

    @Mock lateinit var messageRepository: ChatMessageRepository

    @Mock lateinit var threadRepository: BookingChatThreadRepository

    @Mock lateinit var executor: ScheduledJobExecutor

    @Mock lateinit var storageService: com.qleex.storage.StorageService

    private lateinit var scheduler: ChatRetentionScheduler
    private val fixedNow: Instant = Instant.parse("2026-05-01T12:00:00Z")
    private val clock: Clock = Clock.fixed(fixedNow, ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        scheduler = ChatRetentionScheduler(messageRepository, threadRepository, executor, storageService, clock, retentionDays = 730)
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

        scheduler.deleteRowsAndCollectAttachmentKeys()

        argumentCaptor<Instant>().apply {
            verify(messageRepository).deleteOlderThanExcludingReported(capture())
            val daysAgo = java.time.Duration.between(firstValue, fixedNow).toDays()
            assertEquals(730L, daysAgo)
        }
    }

    @Test
    fun `doCleanup is no-op when nothing to delete`() {
        whenever(messageRepository.deleteOlderThanExcludingReported(any())).thenReturn(0)

        scheduler.deleteRowsAndCollectAttachmentKeys()

        verify(messageRepository).deleteOlderThanExcludingReported(any())
    }
}
