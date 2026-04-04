package com.qleex.favorites

import com.qleex.bot.NotificationService
import com.qleex.common.outbox.DomainEventType
import com.qleex.favorites.dto.FavoriteMilestoneData
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class FavoriteNotificationHandlerTest {

    @Mock lateinit var notificationService: NotificationService

    @Mock lateinit var objectMapper: ObjectMapper

    @InjectMocks lateinit var handler: FavoriteNotificationHandler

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

        verify(notificationService).notifyMasterFavoriteMilestone(data)
    }

    @Test
    fun `supportedTypes contains only FAVORITE_MILESTONE`() {
        val types = handler.supportedTypes()
        assert(types.size == 1)
        assert(types.contains(DomainEventType.FAVORITE_MILESTONE))
    }
}
