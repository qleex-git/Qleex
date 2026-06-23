package com.qleex.inventory

import com.qleex.inventory.entity.InventoryItem
import com.qleex.masters.entity.MasterProfile
import com.qleex.notifications.InboxNotificationService
import com.qleex.notifications.enums.NotificationType
import com.qleex.users.entity.User
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import java.util.UUID

class LowStockNotifierTest {

    private val inboxService: InboxNotificationService = mock()
    private val notifier = LowStockNotifier(inboxService)
    private val userId = UUID.randomUUID()

    private fun item(threshold: Long?, stock: Long): InventoryItem {
        val user: User = mock { on { id } doReturn userId }
        val master: MasterProfile = mock { on { this.user } doReturn user }
        return InventoryItem(
            master = master, name = "Лак", unit = "мл",
            lowStockThresholdMilliunits = threshold, stockMilliunits = stock,
        )
    }

    @Test
    fun `fires once when stock crosses from above the threshold to at or below it`() {
        notifier.notifyIfCrossed(item(threshold = 1_000, stock = 800), beforeStock = 1_500)
        verify(inboxService).create(eq(userId), eq(NotificationType.LOW_STOCK), any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `does not fire when the item has no threshold`() {
        notifier.notifyIfCrossed(item(threshold = null, stock = 0), beforeStock = 100)
        verifyNoInteractions(inboxService)
    }

    @Test
    fun `does not fire when stock was already at or below the threshold`() {
        notifier.notifyIfCrossed(item(threshold = 1_000, stock = 500), beforeStock = 900)
        verifyNoInteractions(inboxService)
    }

    @Test
    fun `does not fire when stock stays above the threshold`() {
        notifier.notifyIfCrossed(item(threshold = 1_000, stock = 1_200), beforeStock = 1_500)
        verifyNoInteractions(inboxService)
    }
}
