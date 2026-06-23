package com.qleex.inventory

import com.qleex.inventory.entity.InventoryItem
import com.qleex.notifications.InboxNotificationService
import com.qleex.notifications.enums.NotificationType
import org.springframework.stereotype.Component

/**
 * #11 склад — fires a single in-app low-stock alert when an item's stock CROSSES from above its
 * low-stock threshold to at/below it (a transition, not every decrement — so it never spams while
 * already low). No-ops when the item has no threshold. Inbox-only (no Telegram/push/email).
 */
@Component
class LowStockNotifier(
    private val inboxService: InboxNotificationService,
) {
    fun notifyIfCrossed(item: InventoryItem, beforeStock: Long) {
        val threshold = item.lowStockThresholdMilliunits ?: return
        if (beforeStock > threshold && item.stockMilliunits <= threshold) {
            val recipientId = item.master.user.id ?: return
            inboxService.create(
                recipientId = recipientId,
                type = NotificationType.LOW_STOCK,
                title = "Заканчивается материал",
                body = "${item.name} — остаток на исходе, пора пополнить",
            )
        }
    }
}
