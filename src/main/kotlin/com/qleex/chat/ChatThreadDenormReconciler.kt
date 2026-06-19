package com.qleex.chat

import com.qleex.chat.repository.BookingChatThreadRepository
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Duration

/**
 * Defense-in-depth for the inbox: the denormalized booking_chat_threads.last_message_* cache is
 * maintained in-transaction on every send, but retention deletes / bugs can drift it. This nightly
 * job recomputes from truth and logs how many rows it corrected (drift > 0 should alert).
 */
@Component
class ChatThreadDenormReconciler(
    private val threadRepository: BookingChatThreadRepository,
    private val executor: ScheduledJobExecutor,
) {
    private val log = LoggerFactory.getLogger(ChatThreadDenormReconciler::class.java)

    @Scheduled(cron = "0 30 3 * * *") // daily at 03:30
    fun reconcile() {
        executor.execute(
            JobConfig(
                name = "chat-denorm-reconcile",
                lockLease = Duration.ofMinutes(10),
                jobCategory = JobCategory.RETENTION,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            doReconcile()
        }
    }

    @Transactional
    fun doReconcile() {
        val drifted = threadRepository.reconcileLastMessage()
        if (drifted > 0) {
            log.warn("chat_denorm_drift: corrected {} booking_chat_threads last_message rows", drifted)
        } else {
            log.debug("chat_denorm_drift: 0 (cache consistent)")
        }
    }
}
