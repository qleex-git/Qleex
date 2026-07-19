package com.qleex.notifications.push

import com.qleex.chat.ChatService
import com.qleex.chat.dto.ChatUnreadTotalDto
import com.qleex.notifications.repository.InboxNotificationRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.whenever
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AppBadgeCountServiceTest {

    @Mock lateinit var inboxNotificationRepository: InboxNotificationRepository

    @Mock lateinit var chatService: ChatService

    private lateinit var service: AppBadgeCountService

    private val userId = UUID.randomUUID()
    private val user = User(role = Role.CLIENT).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, userId)
    }

    @BeforeEach
    fun setUp() {
        service = AppBadgeCountService(inboxNotificationRepository, chatService)
    }

    @Test
    fun `sums unread notifications and unread chat messages`() {
        whenever(inboxNotificationRepository.countUnreadByUserId(userId)).thenReturn(3L)
        whenever(chatService.getUnreadTotal(user)).thenReturn(ChatUnreadTotalDto(count = 4))

        assertEquals(7, service.countFor(user))
    }

    @Test
    fun `returns zero when nothing is unread`() {
        whenever(inboxNotificationRepository.countUnreadByUserId(userId)).thenReturn(0L)
        whenever(chatService.getUnreadTotal(user)).thenReturn(ChatUnreadTotalDto(count = 0))

        assertEquals(0, service.countFor(user))
    }
}
