package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.notifications.entity.InboxNotification
import com.qleex.notifications.enums.NotificationType
import com.qleex.notifications.repository.InboxNotificationRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

/**
 * V40 regression: the baseline inbox_notifications.type CHECK had drifted from the NotificationType
 * enum — four live values (CHAT_MESSAGE, WAITLIST_AVAILABLE, REBOOK_REMINDER, REVIEW_REQUEST) were
 * rejected, so a fresh DB threw on the first chat/waitlist/rebook/review-request in-app notification.
 * Unit tests mock inboxService, so only a real-Postgres insert catches it. This proves V40 lets all
 * current enum values persist.
 */
class InboxNotificationTypeCheckIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var inboxRepository: InboxNotificationRepository

    @Test
    fun `every current NotificationType persists against the V40 CHECK`() {
        val user = userRepository.save(User(role = Role.CLIENT, accountContext = AccountContext.CLIENT))
        for (type in NotificationType.entries) {
            val saved = inboxRepository.saveAndFlush(
                InboxNotification(user = user, type = type, title = "t", body = "b"),
            )
            assertNotNull(saved.id, "type $type must satisfy the inbox_notifications.type CHECK")
        }
    }
}
