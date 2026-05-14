package com.qleex.notifications.admin

import com.qleex.common.exception.NotFoundException
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.repository.NotificationDeliveryRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * PR-24 §13.2 — read-only data access for the email-version archive admin
 * endpoint. Extracted from [EmailDeliveryArchiveAdminController] per the
 * ArchUnit "controllers must not depend on repositories" rule.
 *
 * Single responsibility: look up a [NotificationDelivery] by id, throwing
 * [NotFoundException] when absent.
 *
 * `@Transactional(readOnly = true)` (PR-24 review-fix HIGH-1): keeps the
 * Hibernate session open for the duration of the service method so the
 * controller's `toArchiveDto()` can read `user.id` (LAZY @ManyToOne)
 * without `LazyInitializationException`. The application has
 * `open-in-view: false` (application.yml:40), so without an explicit
 * service-side transaction the session would close immediately after
 * `findById` returns and any subsequent lazy access would throw.
 *
 * The transaction also enforces read-only at the JDBC connection level —
 * defense-in-depth against a future refactor accidentally introducing a
 * mutation through this service path.
 */
@Service
class EmailDeliveryArchiveService(
    private val deliveryRepository: NotificationDeliveryRepository,
) {
    @Transactional(readOnly = true)
    fun findById(id: UUID): NotificationDelivery =
        deliveryRepository.findById(id).orElseThrow {
            NotFoundException("No notification_delivery row for id='$id'")
        }.also {
            // Force the LAZY user proxy to initialise inside the open
            // session so the controller's toArchiveDto() can safely read
            // user.id after the @Transactional boundary closes. Touching
            // any field is sufficient — Hibernate fetches the row.
            it.user.id
        }
}
