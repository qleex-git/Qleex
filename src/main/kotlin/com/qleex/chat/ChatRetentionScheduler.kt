package com.qleex.chat

import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.chat.repository.ChatMessageRepository
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

@Component
class ChatRetentionScheduler(
    private val messageRepository: ChatMessageRepository,
    private val threadRepository: BookingChatThreadRepository,
    private val executor: ScheduledJobExecutor,
    private val storageService: com.qleex.storage.StorageService,
    private val clock: Clock,
    // F87: retention window now configurable instead of a hardcoded 2y
    // constant. Default `730` keeps existing prod behaviour; ops can tune
    // per-environment via `app.chat.retention.messages-days`.
    @Value("\${app.chat.retention.messages-days:730}") private val retentionDays: Long,
) {
    private val log = LoggerFactory.getLogger(ChatRetentionScheduler::class.java)

    @Scheduled(cron = "0 0 4 1 * *") // 1st of each month at 4:00
    fun cleanupOldMessages() {
        executor.execute(
            JobConfig(
                name = "chat-retention",
                lockLease = Duration.ofHours(1),
                jobCategory = JobCategory.RETENTION,
                batchSize = 500,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            doCleanup()
        }
    }

    @Transactional
    fun doCleanup() {
        val cutoff = Instant.now(clock).minus(retentionDays, ChronoUnit.DAYS)
        // Delete the S3 attachment objects first (best-effort) so purged photos don't orphan.
        val keys = messageRepository.findAttachmentKeysOlderThanExcludingReported(cutoff)
        for (key in keys) {
            runCatching { storageService.deleteObject(key) }
                .onFailure { log.warn("Chat retention: failed to delete attachment {}: {}", key, it.message) }
        }
        if (keys.isNotEmpty()) log.info("Chat retention: deleted {} attachment objects", keys.size)
        val deletedMessages = messageRepository.deleteOlderThanExcludingReported(cutoff)
        if (deletedMessages > 0) {
            log.info("Chat retention: deleted {} old messages", deletedMessages)
        }
    }
}
