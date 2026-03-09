package com.qleex.notifications

import com.qleex.notifications.dto.InboxNotificationDto
import com.qleex.notifications.entity.InboxNotification
import com.qleex.notifications.enums.NotificationEntityType
import com.qleex.notifications.enums.NotificationType
import com.qleex.notifications.repository.InboxNotificationRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class InboxNotificationService(
    private val repository: InboxNotificationRepository,
    private val userRepository: UserRepository,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(InboxNotificationService::class.java)

    @Transactional
    fun create(
        recipientId: UUID,
        type: NotificationType,
        title: String,
        body: String,
        entityId: UUID? = null,
        entityType: NotificationEntityType? = null,
    ) {
        val user = userRepository.findById(recipientId).orElse(null)
        if (user == null) {
            log.warn("Inbox notification skipped: user {} not found", recipientId)
            return
        }
        if (entityId != null && repository.existsByUserIdAndTypeAndEntityId(user.id!!, type, entityId)) {
            log.debug("Inbox notification dedup: {} {} {} already exists", recipientId, type, entityId)
            return
        }
        val safeTitle = title.trim().replace(Regex("\\s+"), " ").take(100)
        val safeBody = body.trim().replace(Regex("\\s+"), " ").take(200)

        repository.save(
            InboxNotification(
                user = user,
                type = type,
                title = safeTitle,
                body = safeBody,
                entityId = entityId,
                entityType = entityType,
            )
        )
        meterRegistry.counter("inbox.created", "type", type.name).increment()
    }

    fun list(user: User, page: Int, size: Int): List<InboxNotificationDto> {
        val safePage = page.coerceAtLeast(0)
        val safeSize = size.coerceIn(1, 50)
        val pageable = PageRequest.of(safePage, safeSize)
        return repository.findAllByUserIdOrderByCreatedAtDesc(user.id!!, pageable)
            .content.map { InboxNotificationDto.from(it) }
    }

    fun unreadCount(user: User): Long = repository.countUnreadByUserId(user.id!!)

    @Transactional
    fun markRead(user: User, ids: List<UUID>?): Int {
        val now = Instant.now()
        val count = if (ids.isNullOrEmpty()) {
            repository.markAllReadByUserId(user.id!!, now)
        } else {
            repository.markReadByIds(ids, user.id!!, now)
        }
        meterRegistry.counter("inbox.mark_read").increment(count.toDouble())
        return count
    }

    @Scheduled(cron = "0 0 4 * * *")
    @Transactional
    fun purgeOldNotifications() {
        val cutoff = Instant.now().minus(90, ChronoUnit.DAYS)
        val deleted = repository.deleteOlderThan(cutoff)
        if (deleted > 0) {
            log.info("Purged {} old inbox notifications", deleted)
            meterRegistry.counter("inbox.purged").increment(deleted.toDouble())
        }
    }
}
