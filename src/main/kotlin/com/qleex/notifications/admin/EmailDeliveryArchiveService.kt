package com.qleex.notifications.admin

import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.repository.NotificationDeliveryRepository
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * PR-24 §13.2 — read-only data access for the email-version archive admin
 * endpoint. Extracted from [EmailDeliveryArchiveAdminController] per the
 * ArchUnit "controllers must not depend on repositories" rule.
 *
 * Single responsibility: look up a [NotificationDelivery] by id, throwing
 * [NotFoundException] when absent. Read-only — no mutation, no
 * `@Transactional` (Spring Data JPA's default-enabled tx for read methods
 * via the repository proxy is sufficient).
 */
@Service
class EmailDeliveryArchiveService(
    private val deliveryRepository: NotificationDeliveryRepository,
) {
    fun findById(id: UUID): NotificationDelivery =
        deliveryRepository.findById(id).orElseThrow {
            NotFoundException("No notification_delivery row for id='$id'")
        }
}
