package com.qleex.common.outbox

import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Duration

@Component
class OutboxProcessor(
    private val executor: ScheduledJobExecutor,
    private val processingService: OutboxProcessingService,
) {
    @Scheduled(fixedDelayString = "\${app.scheduling.outbox-delay:5000}")
    fun processOutbox() {
        executor.execute(
            JobConfig(
                name = "outbox-processor",
                lockLease = Duration.ofMinutes(2),
                jobCategory = JobCategory.GENERAL,
                batchSize = 100,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            processingService.processEvents()
        }
    }
}
