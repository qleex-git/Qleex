package com.qleex.notifications.preferences

import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.dto.UpdateNotificationPreferencesDto
import com.qleex.notifications.entity.NotificationPreference
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.push.PushEndpointService
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class NotificationPreferenceServiceTest {

    @Mock lateinit var repository: NotificationPreferenceRepository

    @Mock lateinit var contactResolver: UserContactResolver

    @Mock lateinit var pushEndpointService: PushEndpointService

    @Mock lateinit var optOutRepository: NotificationCategoryOptOutRepository

    private lateinit var service: NotificationPreferenceService

    private val userId = UUID.randomUUID()
    private val user = User(role = Role.CLIENT).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, userId)
    }

    @BeforeEach
    fun setUp() {
        service = NotificationPreferenceService(repository, contactResolver, pushEndpointService, optOutRepository)
    }

    @Test
    fun `getPreferences returns defaults when no rows (email=true, sms=false)`() {
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo(email = "user@example.com", phone = "+79991234567"))

        val prefs = service.getPreferences(user)

        assertTrue(prefs.email.enabled)
        assertTrue(prefs.email.available)
        assertFalse(prefs.sms.enabled)
        assertTrue(prefs.sms.available)
    }

    @Test
    fun `getPreferences returns stored values`() {
        val emailPref = NotificationPreference(user = user, channel = NotificationChannel.EMAIL, enabled = false)
        val smsPref = NotificationPreference(user = user, channel = NotificationChannel.SMS, enabled = true)
        whenever(repository.findAllByUserId(userId)).thenReturn(listOf(emailPref, smsPref))
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo(email = "user@example.com", phone = "+79991234567"))

        val prefs = service.getPreferences(user)

        assertFalse(prefs.email.enabled)
        assertTrue(prefs.sms.enabled)
    }

    @Test
    fun `getPreferences includes contactMasked`() {
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo(email = "user@example.com", phone = "+79991234567"))

        val prefs = service.getPreferences(user)

        assertEquals("u***@example.com", prefs.email.contactMasked)
        assertEquals("+7***4567", prefs.sms.contactMasked)
    }

    @Test
    fun `updatePreferences creates row if not exists`() {
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo(email = "user@example.com", phone = null))
        whenever(repository.findByUserIdAndChannel(userId, NotificationChannel.EMAIL)).thenReturn(null)
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(repository.save(any<NotificationPreference>())).thenAnswer { it.arguments[0] }

        service.updatePreferences(user, UpdateNotificationPreferencesDto(email = false))

        verify(repository).save(argThat<NotificationPreference> {
            channel == NotificationChannel.EMAIL && !enabled
        })
    }

    @Test
    fun `updatePreferences updates existing row`() {
        val existing = NotificationPreference(user = user, channel = NotificationChannel.EMAIL, enabled = true)
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo(email = "user@example.com", phone = null))
        whenever(repository.findByUserIdAndChannel(userId, NotificationChannel.EMAIL)).thenReturn(existing)
        whenever(repository.findAllByUserId(userId)).thenReturn(listOf(existing))
        whenever(repository.save(any<NotificationPreference>())).thenAnswer { it.arguments[0] }

        service.updatePreferences(user, UpdateNotificationPreferencesDto(email = false))

        assertFalse(existing.enabled)
        verify(repository).save(existing)
    }

    @Test
    fun `telegram always enabled=hasChatId, editable=false`() {
        user.telegramClientChatId = 123456L
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo(email = null, phone = null))

        val prefs = service.getPreferences(user)

        assertTrue(prefs.telegram.enabled)
        assertTrue(prefs.telegram.available)
        assertFalse(prefs.telegram.editable)
        assertNull(prefs.telegram.contactMasked)
    }

    @Test
    fun `update unavailable channel silently ignored`() {
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo(email = null, phone = null))
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())

        service.updatePreferences(user, UpdateNotificationPreferencesDto(email = true, sms = true))

        verify(repository, never()).save(any<NotificationPreference>())
    }
}
