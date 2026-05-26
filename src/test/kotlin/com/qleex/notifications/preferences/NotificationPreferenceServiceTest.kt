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

    @Mock lateinit var settingsRepository: com.qleex.notifications.repository.UserNotificationSettingsRepository

    private lateinit var service: NotificationPreferenceService

    private val userId = UUID.randomUUID()
    private val user = User(role = Role.CLIENT).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, userId)
    }

    @BeforeEach
    fun setUp() {
        service = NotificationPreferenceService(
            repository, contactResolver, pushEndpointService, optOutRepository,
            settingsRepository, // Stage 5
            java.time.Clock.systemUTC(), // Stage-5 review MEDIUM — Clock-injected
        )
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
        assertEquals("+7***", prefs.sms.contactMasked)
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

    // ── Stage 5: quiet-hours + categories Map ────────────────────────────

    @Test
    fun `getPreferences exposes quietHours when settings row is set`() {
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo("e@x", "+79991112233"))
        whenever(pushEndpointService.hasActiveEndpoints(userId)).thenReturn(false)
        whenever(optOutRepository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(settingsRepository.findByUserId(userId)).thenReturn(
            com.qleex.notifications.entity.UserNotificationSettings(
                userId = userId,
                user = user,
                quietHoursStart = java.time.LocalTime.of(22, 0),
                quietHoursEnd = java.time.LocalTime.of(8, 0),
                quietHoursTz = "Europe/Moscow",
            ),
        )

        val prefs = service.getPreferences(user)

        assertNotNull(prefs.quietHours)
        assertEquals("22:00", prefs.quietHours!!.start)
        assertEquals("08:00", prefs.quietHours!!.end)
        assertEquals("Europe/Moscow", prefs.quietHours!!.timezone)
    }

    @Test
    fun `getPreferences surfaces all 6 SuppressionCategory values in categories map`() {
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo(null, null))
        whenever(pushEndpointService.hasActiveEndpoints(userId)).thenReturn(false)
        whenever(optOutRepository.findAllByUserId(userId)).thenReturn(
            listOf(
                com.qleex.retention.entity.NotificationCategoryOptOut(
                    user = user,
                    category = com.qleex.retention.enums.SuppressionCategory.PROMO_CAMPAIGNS,
                ),
            ),
        )

        val prefs = service.getPreferences(user)

        assertEquals(com.qleex.retention.enums.SuppressionCategory.entries.size, prefs.categories.size)
        assertEquals(false, prefs.categories[com.qleex.retention.enums.SuppressionCategory.PROMO_CAMPAIGNS])
        assertEquals(true, prefs.categories[com.qleex.retention.enums.SuppressionCategory.REBOOK_REMINDERS])
        assertEquals(true, prefs.categories[com.qleex.retention.enums.SuppressionCategory.DAILY_SUMMARY])
    }

    @Test
    fun `updatePreferences applies quietHours - creates new settings row`() {
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo("e@x", null))
        whenever(pushEndpointService.hasActiveEndpoints(userId)).thenReturn(false)
        whenever(optOutRepository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(settingsRepository.findByUserId(userId)).thenReturn(null)
        whenever(settingsRepository.save(any<com.qleex.notifications.entity.UserNotificationSettings>()))
            .thenAnswer { it.arguments[0] }

        service.updatePreferences(
            user,
            UpdateNotificationPreferencesDto(
                quietHours = com.qleex.notifications.dto.QuietHoursDto(
                    start = "22:00",
                    end = "08:00",
                    timezone = "Europe/Moscow",
                ),
            ),
        )

        verify(settingsRepository).save(argThat<com.qleex.notifications.entity.UserNotificationSettings> {
            this.quietHoursStart == java.time.LocalTime.of(22, 0) &&
                this.quietHoursEnd == java.time.LocalTime.of(8, 0) &&
                this.quietHoursTz == "Europe/Moscow"
        })
    }

    @Test
    fun `updatePreferences rejects bad timezone with BusinessRuleException`() {
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo("e@x", null))

        assertThrows(com.qleex.common.exception.BusinessRuleException::class.java) {
            service.updatePreferences(
                user,
                UpdateNotificationPreferencesDto(
                    quietHours = com.qleex.notifications.dto.QuietHoursDto(
                        start = "22:00",
                        end = "08:00",
                        timezone = "Not/Real",
                    ),
                ),
            )
        }
    }

    @Test
    fun `updatePreferences rejects malformed HHmm with BusinessRuleException`() {
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo("e@x", null))

        assertThrows(com.qleex.common.exception.BusinessRuleException::class.java) {
            service.updatePreferences(
                user,
                UpdateNotificationPreferencesDto(
                    quietHours = com.qleex.notifications.dto.QuietHoursDto(
                        start = "25:00",
                        end = "08:00",
                        timezone = "Europe/Moscow",
                    ),
                ),
            )
        }
    }

    @Test
    fun `updatePreferences clearQuietHours nulls the triple on existing row`() {
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo("e@x", null))
        whenever(pushEndpointService.hasActiveEndpoints(userId)).thenReturn(false)
        whenever(optOutRepository.findAllByUserId(userId)).thenReturn(emptyList())
        val existing = com.qleex.notifications.entity.UserNotificationSettings(
            userId = userId,
            user = user,
            quietHoursStart = java.time.LocalTime.of(22, 0),
            quietHoursEnd = java.time.LocalTime.of(8, 0),
            quietHoursTz = "Europe/Moscow",
        )
        whenever(settingsRepository.findByUserId(userId)).thenReturn(existing)
        whenever(settingsRepository.save(any<com.qleex.notifications.entity.UserNotificationSettings>()))
            .thenAnswer { it.arguments[0] }

        service.updatePreferences(user, UpdateNotificationPreferencesDto(clearQuietHours = true))

        assertNull(existing.quietHoursStart)
        assertNull(existing.quietHoursEnd)
        assertNull(existing.quietHoursTz)
        verify(settingsRepository).save(existing)
    }

    @Test
    fun `updatePreferences applies categories map - PROMO_CAMPAIGNS off creates opt-out row`() {
        whenever(repository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(contactResolver.resolveVerifiedContacts(userId))
            .thenReturn(UserContactResolver.ContactInfo("e@x", null))
        whenever(pushEndpointService.hasActiveEndpoints(userId)).thenReturn(false)
        whenever(optOutRepository.findAllByUserId(userId)).thenReturn(emptyList())
        whenever(optOutRepository.findByUserIdAndCategory(userId, com.qleex.retention.enums.SuppressionCategory.PROMO_CAMPAIGNS))
            .thenReturn(null)
        whenever(optOutRepository.save(any<com.qleex.retention.entity.NotificationCategoryOptOut>()))
            .thenAnswer { it.arguments[0] }

        service.updatePreferences(
            user,
            UpdateNotificationPreferencesDto(
                categories = mapOf(com.qleex.retention.enums.SuppressionCategory.PROMO_CAMPAIGNS to false),
            ),
        )

        verify(optOutRepository).save(argThat<com.qleex.retention.entity.NotificationCategoryOptOut> {
            this.category == com.qleex.retention.enums.SuppressionCategory.PROMO_CAMPAIGNS && this.user.id == userId
        })
    }
}
