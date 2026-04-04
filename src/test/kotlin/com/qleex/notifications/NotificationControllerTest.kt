package com.qleex.notifications

import com.qleex.notifications.dto.*
import com.qleex.notifications.enums.NotificationEntityType
import com.qleex.notifications.enums.NotificationType
import com.qleex.notifications.preferences.NotificationPreferenceService
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class NotificationControllerTest {

    @Mock lateinit var service: InboxNotificationService

    @Mock lateinit var preferenceService: NotificationPreferenceService

    private lateinit var controller: NotificationController

    private val userId = UUID.randomUUID()
    private val user = User(role = Role.CLIENT).apply {
        val idField = User::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(this, userId)
    }

    @BeforeEach
    fun setUp() {
        controller = NotificationController(service, preferenceService)
    }

    @Test
    fun `GET notifications returns paginated list`() {
        val dto = InboxNotificationDto(
            id = UUID.randomUUID(),
            type = NotificationType.BOOKING_CREATED,
            title = "Test",
            body = "Body",
            entityId = UUID.randomUUID(),
            entityType = NotificationEntityType.BOOKING,
            read = false,
            createdAt = Instant.now(),
        )
        whenever(service.list(user, 0, 20)).thenReturn(listOf(dto))

        val response = controller.list(user, 0, 20)

        assertTrue(response.body!!.success)
        assertEquals(1, response.body!!.data!!.size)
        assertEquals("Test", response.body!!.data!![0].title)
    }

    @Test
    fun `GET unread-count returns count`() {
        whenever(service.unreadCount(user)).thenReturn(5L)

        val response = controller.unreadCount(user)

        assertTrue(response.body!!.success)
        assertEquals(5L, response.body!!.data!!.count)
    }

    @Test
    fun `POST mark-read with ids works`() {
        val ids = listOf(UUID.randomUUID())
        whenever(service.markRead(user, ids)).thenReturn(1)

        val response = controller.markRead(user, com.qleex.notifications.dto.MarkReadRequestDto(ids))

        assertTrue(response.body!!.success)
        verify(service).markRead(user, ids)
    }

    @Test
    fun `POST mark-read without body marks all`() {
        whenever(service.markRead(user, null)).thenReturn(3)

        val response = controller.markRead(user, null)

        assertTrue(response.body!!.success)
        verify(service).markRead(user, null)
    }

    @Test
    fun `GET preferences returns defaults for new user`() {
        val prefs = NotificationPreferencesDto(
            telegram = ChannelPreferenceDto(enabled = false, available = false, editable = false, contactMasked = null),
            email = ChannelPreferenceDto(enabled = true, available = true, editable = true, contactMasked = "u***@example.com"),
            sms = ChannelPreferenceDto(enabled = false, available = true, editable = true, contactMasked = "+7***4567"),
            push = ChannelPreferenceDto(enabled = false, available = false, editable = false, contactMasked = null),
        )
        whenever(preferenceService.getPreferences(user)).thenReturn(prefs)

        val response = controller.getPreferences(user)

        assertTrue(response.body!!.success)
        assertTrue(response.body!!.data!!.email.enabled)
        assertFalse(response.body!!.data!!.sms.enabled)
    }

    @Test
    fun `PUT preferences updates email and sms`() {
        val dto = UpdateNotificationPreferencesDto(email = false, sms = true)
        val prefs = NotificationPreferencesDto(
            telegram = ChannelPreferenceDto(enabled = false, available = false, editable = false, contactMasked = null),
            email = ChannelPreferenceDto(enabled = false, available = true, editable = true, contactMasked = "u***@example.com"),
            sms = ChannelPreferenceDto(enabled = true, available = true, editable = true, contactMasked = "+7***4567"),
            push = ChannelPreferenceDto(enabled = false, available = false, editable = false, contactMasked = null),
        )
        whenever(preferenceService.updatePreferences(user, dto)).thenReturn(prefs)

        val response = controller.updatePreferences(user, dto)

        assertTrue(response.body!!.success)
        assertFalse(response.body!!.data!!.email.enabled)
        assertTrue(response.body!!.data!!.sms.enabled)
    }

    @Test
    fun `PUT preferences null fields leave unchanged`() {
        val dto = UpdateNotificationPreferencesDto(email = null, sms = null)
        val prefs = NotificationPreferencesDto(
            telegram = ChannelPreferenceDto(enabled = false, available = false, editable = false, contactMasked = null),
            email = ChannelPreferenceDto(enabled = true, available = true, editable = true, contactMasked = "u***@example.com"),
            sms = ChannelPreferenceDto(enabled = false, available = true, editable = true, contactMasked = "+7***4567"),
            push = ChannelPreferenceDto(enabled = false, available = false, editable = false, contactMasked = null),
        )
        whenever(preferenceService.updatePreferences(user, dto)).thenReturn(prefs)

        val response = controller.updatePreferences(user, dto)

        assertTrue(response.body!!.success)
        assertTrue(response.body!!.data!!.email.enabled)
    }
}
