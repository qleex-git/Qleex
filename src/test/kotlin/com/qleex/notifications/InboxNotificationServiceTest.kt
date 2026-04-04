package com.qleex.notifications

import com.qleex.notifications.entity.InboxNotification
import com.qleex.notifications.enums.NotificationEntityType
import com.qleex.notifications.enums.NotificationType
import com.qleex.notifications.repository.InboxNotificationRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import java.time.Instant
import java.util.*

@ExtendWith(MockitoExtension::class)
class InboxNotificationServiceTest {

    @Mock lateinit var repository: InboxNotificationRepository

    @Mock lateinit var userRepository: UserRepository

    private lateinit var meterRegistry: MeterRegistry
    private lateinit var service: InboxNotificationService

    private val userId = UUID.randomUUID()
    private val user = User(role = Role.CLIENT).apply {
        val idField = User::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(this, userId)
    }

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
        service = InboxNotificationService(repository, userRepository, meterRegistry)
    }

    @Test
    fun `create saves notification for valid user`() {
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(repository.existsByUserIdAndTypeAndEntityId(any(), any(), any())).thenReturn(false)
        whenever(repository.save(any<InboxNotification>())).thenAnswer { it.arguments[0] }

        service.create(userId, NotificationType.BOOKING_CREATED, "Title", "Body", UUID.randomUUID(), NotificationEntityType.BOOKING)

        verify(repository).save(argThat<InboxNotification> {
            this.title == "Title" && this.body == "Body" && this.type == NotificationType.BOOKING_CREATED
        })
        assertEquals(1.0, meterRegistry.counter("inbox.created", "type", "BOOKING_CREATED").count())
    }

    @Test
    fun `create skips when user not found`() {
        whenever(userRepository.findById(userId)).thenReturn(Optional.empty())

        service.create(userId, NotificationType.BOOKING_CREATED, "Title", "Body")

        verify(repository, never()).save(any<InboxNotification>())
    }

    @Test
    fun `create dedup skips when same user-type-entityId exists`() {
        val entityId = UUID.randomUUID()
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(repository.existsByUserIdAndTypeAndEntityId(userId, NotificationType.BOOKING_CREATED, entityId)).thenReturn(true)

        service.create(userId, NotificationType.BOOKING_CREATED, "Title", "Body", entityId, NotificationEntityType.BOOKING)

        verify(repository, never()).save(any<InboxNotification>())
    }

    @Test
    fun `create truncates long title and body`() {
        whenever(userRepository.findById(userId)).thenReturn(Optional.of(user))
        whenever(repository.save(any<InboxNotification>())).thenAnswer { it.arguments[0] }

        val longTitle = "A".repeat(200)
        val longBody = "B".repeat(300)
        service.create(userId, NotificationType.BOOKING_CREATED, longTitle, longBody)

        verify(repository).save(argThat<InboxNotification> {
            this.title.length == 100 && this.body.length == 200
        })
    }

    @Test
    fun `list returns paginated notifications ordered by createdAt desc`() {
        val notification = InboxNotification(
            user = user, type = NotificationType.BOOKING_CREATED,
            title = "Test", body = "Body", createdAt = Instant.now(),
        ).apply {
            val idField = InboxNotification::class.java.getDeclaredField("id")
            idField.isAccessible = true
            idField.set(this, UUID.randomUUID())
        }
        val page = PageImpl(listOf(notification))
        whenever(repository.findAllByUserIdOrderByCreatedAtDesc(eq(userId), any())).thenReturn(page)

        val result = service.list(user, 0, 20)

        assertEquals(1, result.size)
        assertEquals("Test", result[0].title)
    }

    @Test
    fun `list clamps page and size`() {
        val page = PageImpl(emptyList<InboxNotification>())
        whenever(repository.findAllByUserIdOrderByCreatedAtDesc(eq(userId), any())).thenReturn(page)

        service.list(user, -1, 100)

        verify(repository).findAllByUserIdOrderByCreatedAtDesc(eq(userId), eq(PageRequest.of(0, 50)))
    }

    @Test
    fun `unreadCount returns correct count`() {
        whenever(repository.countUnreadByUserId(userId)).thenReturn(5L)

        assertEquals(5L, service.unreadCount(user))
    }

    @Test
    fun `markRead with ids marks only specified notifications`() {
        val ids = listOf(UUID.randomUUID(), UUID.randomUUID())
        whenever(repository.markReadByIds(eq(ids), eq(userId), any())).thenReturn(2)

        val count = service.markRead(user, ids)

        assertEquals(2, count)
        verify(repository).markReadByIds(eq(ids), eq(userId), any())
        verify(repository, never()).markAllReadByUserId(any(), any())
    }

    @Test
    fun `markRead without ids marks all unread for user`() {
        whenever(repository.markAllReadByUserId(eq(userId), any())).thenReturn(3)

        val count = service.markRead(user, null)

        assertEquals(3, count)
        verify(repository).markAllReadByUserId(eq(userId), any())
    }

    @Test
    fun `markRead ignores ids belonging to other users`() {
        val ids = listOf(UUID.randomUUID())
        whenever(repository.markReadByIds(eq(ids), eq(userId), any())).thenReturn(0)

        val count = service.markRead(user, ids)

        assertEquals(0, count)
    }
}
