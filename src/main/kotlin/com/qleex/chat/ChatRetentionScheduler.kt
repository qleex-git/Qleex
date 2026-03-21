package com.qleex.chat

import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.chat.repository.ChatMessageRepository
import com.qleex.common.lock.SchedulerLockService
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

@Component
class ChatRetentionScheduler(
    private val messageRepository: ChatMessageRepository,
    private val threadRepository: BookingChatThreadRepository,
    private val lockService: SchedulerLockService,
) {
    private val log = LoggerFactory.getLogger(ChatRetentionScheduler::class.java)

    companion object {
        const val RETENTION_YEARS = 2L
    }

    @Scheduled(cron = "0 0 4 1 * *") // 1st of each month at 4:00
    fun cleanupOldMessages() {
        lockService.withLock("chat-retention", Duration.ofHours(1)) {
            doCleanup()
        }
    }

    @Transactional
    fun doCleanup() {
        val cutoff = Instant.now().minus(RETENTION_YEARS * 365, ChronoUnit.DAYS)
        val deletedMessages = messageRepository.deleteOlderThanExcludingReported(cutoff)
        if (deletedMessages > 0) {
            log.info("Chat retention: deleted {} old messages", deletedMessages)
        }
    }
}
