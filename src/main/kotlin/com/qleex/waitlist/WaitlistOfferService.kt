package com.qleex.waitlist

import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.waitlist.dto.WaitlistNotificationData
import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.repository.WaitlistEntryRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

@Service
class WaitlistOfferService(
    private val repository: WaitlistEntryRepository,
    private val outboxService: OutboxService,
    private val properties: WaitlistProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun issueOffer(entry: WaitlistEntry) {
        if (entry.status != WaitlistEntryStatus.ACTIVE) {
            log.debug("Skipping offer for entry {} — status is {}", entry.id, entry.status)
            return
        }

        // B2.5: validate master/service still active before offering
        if (!entry.master.isActive) {
            log.info("Skipping offer for entry {} — master {} inactive", entry.id, entry.master.id)
            return // Entry remains ACTIVE — scheduler will re-evaluate or expire
        }
        if (!entry.service.isActive) {
            log.info("Skipping offer for entry {} — service {} inactive", entry.id, entry.service.id)
            return // Entry remains ACTIVE — scheduler will re-evaluate or expire
        }

        val now = Instant.now(clock)
        entry.status = WaitlistEntryStatus.OFFERED
        entry.offeredAt = now
        entry.offerExpiresAt = now.plusSeconds(properties.offerExpiryMinutes * 60L)

        // B2.5: @Version optimistic lock — catch concurrent modification
        try {
            repository.save(entry)
        } catch (e: ObjectOptimisticLockingFailureException) {
            log.info("Concurrent modification on entry {} — skipping offer", entry.id)
            meterRegistry.counter("waitlist.offer_conflict").increment()
            return
        }

        val master = entry.master
        outboxService.publish(
            DomainEvent.WaitlistSlotAvailable(
                aggregateId = entry.id!!,
                data = WaitlistNotificationData(
                    entryId = entry.id!!,
                    clientId = entry.client.id!!,
                    clientChatId = entry.client.telegramClientChatId,
                    masterId = master.user.id!!,
                    masterProfileId = master.id!!,
                    masterDisplayName = master.displayName,
                    masterSlug = master.slug,
                    serviceId = entry.service.id!!,
                    serviceName = entry.service.name,
                    desiredDate = entry.desiredDate,
                    masterTimezone = master.timezone,
                ),
            ),
        )

        meterRegistry.counter("waitlist.offered").increment()
        log.info("Issued waitlist offer for entry {} to client {}", entry.id, entry.client.id)
    }
}
