package com.qleex.notifications.push

import com.qleex.chat.ChatService
import com.qleex.notifications.repository.InboxNotificationRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service

/**
 * The unified "needs attention" count for the browser app-icon Badging API —
 * unread in-app notifications + unread chat messages. This is exactly what the
 * client app sums for its tab badges, so the OS app-icon count and the in-app
 * badges agree while the app is closed (the service worker sets it from the
 * push payload's `unread`).
 *
 * Master-only pending bookings are intentionally NOT added: a push endpoint does
 * not carry which PWA surface (client vs master) it belongs to, so the master
 * closed-app badge would over/undercount. The master app adds pending client-side
 * on open. Both counts are single indexed COUNT queries.
 *
 * Coupling note: this makes `notifications.push` depend (read-only) on `chat`.
 * Acceptable in the monolith; if either module is ever extracted, invert the
 * chat-count dependency behind an interface. Only ever called for recipients with
 * a web endpoint — see PushDeliveryOrchestrator (native-only users skip it).
 */
@Service
class AppBadgeCountService(
    private val inboxNotificationRepository: InboxNotificationRepository,
    private val chatService: ChatService,
) {
    fun countFor(user: User): Int {
        val userId = user.id ?: return 0
        val notifications = inboxNotificationRepository.countUnreadByUserId(userId)
        val chat = chatService.getUnreadTotal(user).count
        return notifications.toInt() + chat
    }
}
