package com.qleex.favorites

import com.qleex.bot.NotificationService
import com.qleex.common.outbox.DomainEventType
import com.qleex.favorites.dto.FavoriteMilestoneData
import com.qleex.notifications.dedup.TelegramDeliveryDedup
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FavoriteNotificationHandlerTest {

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var objectMapper: ObjectMapper

    @Mock lateinit var telegramDedup: TelegramDeliveryDedup

    private lateinit var handler: FavoriteNotificationHandler

    @BeforeEach
    fun setUp() {
        handler = FavoriteNotificationHandler(notificationService, objectMapper, telegramDedup)
        // Wave 2b.5 — pass-through default; replay-skip path tested below.
        whenever(telegramDedup.onceForUser(any(), any(), any(), any())).thenAnswer { inv ->
            (inv.arguments[3] as () -> Unit).invoke()
            true
        }
    }

    @Test
    fun `handles FAVORITE_MILESTONE and dispatches to notificationService`() {
        val masterId = UUID.randomUUID()
        val data = FavoriteMilestoneData(
            masterId = masterId,
            masterChatId = 12345L,
            milestone = 10,
            masterDisplayName = "Master",
        )
        val payload = """{"masterId":"$masterId","masterChatId":12345,"milestone":10,"masterDisplayName":"Master"}"""

        whenever(objectMapper.readValue(eq(payload), eq(FavoriteMilestoneData::class.java))).thenReturn(data)

        handler.handle(DomainEventType.FAVORITE_MILESTONE, payload, masterId)

        verify(telegramDedup).onceForUser(eq(masterId), eq(masterId), eq("FAVORITE_MILESTONE"), any())
        verify(notificationService).notifyMasterFavoriteMilestone(data)
    }

    @Test
    fun `dedup skip short-circuits notify on outbox replay`() {
        val masterId = UUID.randomUUID()
        val data = FavoriteMilestoneData(masterId, 12345L, 10, "Master")
        val payload = "{}"
        whenever(objectMapper.readValue(eq(payload), eq(FavoriteMilestoneData::class.java))).thenReturn(data)
        whenever(telegramDedup.onceForUser(any(), eq(masterId), any(), any())).thenReturn(false)

        handler.handle(DomainEventType.FAVORITE_MILESTONE, payload, masterId)

        verify(notificationService, never()).notifyMasterFavoriteMilestone(any())
    }

    @Test
    fun `supportedTypes contains only FAVORITE_MILESTONE`() {
        val types = handler.supportedTypes()
        assert(types.size == 1)
        assert(types.contains(DomainEventType.FAVORITE_MILESTONE))
    }
}
