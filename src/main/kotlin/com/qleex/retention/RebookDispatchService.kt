package com.qleex.retention

import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.retention.dto.EligibilityEvaluation
import com.qleex.retention.dto.RebookCandidateProjection
import com.qleex.retention.dto.RebookRecommendation
import com.qleex.retention.dto.RebookReminderEventData
import com.qleex.retention.entity.RetentionReminder
import com.qleex.retention.enums.ReminderStatus
import com.qleex.retention.enums.ReminderTriggerType
import com.qleex.retention.repository.RetentionReminderRepository
import com.qleex.users.entity.User
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

@Service
class RebookDispatchService(
    private val reminderRepository: RetentionReminderRepository,
    private val outboxService: OutboxService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    @Transactional
    fun dispatch(
        client: User,
        master: MasterProfile,
        evaluation: EligibilityEvaluation,
        recommendation: RebookRecommendation,
        candidate: RebookCandidateProjection,
    ) {
        val reminder = reminderRepository.save(
            RetentionReminder(
                client = client,
                master = master,
                serviceId = recommendation.serviceId,
                triggerType = ReminderTriggerType.SMART_REBOOK,
                status = ReminderStatus.QUEUED,
                overdueDays = evaluation.overdueDays,
                predictedNextVisitAt = evaluation.predictedNextVisit,
                nextSlotAt = recommendation.nextSlotAt,
            )
        )

        outboxService.publish(
            DomainEvent.RebookReminder(
                aggregateId = reminder.id!!,
                data = RebookReminderEventData(
                    reminderId = reminder.id!!,
                    clientId = client.id!!,
                    clientChatId = client.telegramClientChatId,
                    clientTimezone = null,
                    masterId = master.user.id!!,
                    masterProfileId = master.id!!,
                    masterDisplayName = candidate.getMasterDisplayName(),
                    masterSlug = candidate.getMasterSlug(),
                    serviceId = recommendation.serviceId,
                    serviceName = recommendation.serviceName,
                    nextSlotAt = recommendation.nextSlotAt,
                    overdueDays = evaluation.overdueDays,
                    masterTimezone = candidate.getMasterTimezone(),
                    deepLinkUrl = recommendation.deepLinkUrl,
                ),
            )
        )

        reminder.status = ReminderStatus.DISPATCHED
        reminder.dispatchedAt = Instant.now(clock)
        reminderRepository.save(reminder)

        meterRegistry.counter("retention.dispatched", "trigger", "SMART_REBOOK").increment()
        if (recommendation.nextSlotAt != null) {
            meterRegistry.counter("retention.with_slot").increment()
        } else {
            meterRegistry.counter("retention.without_slot").increment()
        }
    }
}
