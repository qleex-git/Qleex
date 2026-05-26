package com.qleex.retention

import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.preferences.NotificationPreferenceService
import com.qleex.notifications.push.PushEndpointService
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.retention.entity.NotificationCategoryOptOut
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.testUser
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class RebookOptOutTest {

    @Mock lateinit var prefRepository: NotificationPreferenceRepository

    @Mock lateinit var contactResolver: UserContactResolver

    @Mock lateinit var pushEndpointService: PushEndpointService

    @Mock lateinit var optOutRepository: NotificationCategoryOptOutRepository

    private lateinit var service: NotificationPreferenceService
    private val user = testUser()

    @BeforeEach
    fun setUp() {
        service = NotificationPreferenceService(
            prefRepository, contactResolver, pushEndpointService, optOutRepository,
            org.mockito.kotlin.mock(), // UserNotificationSettingsRepository (Stage 5)
            java.time.Clock.systemUTC(), // Stage-5 review MEDIUM — Clock-injected
        )
        whenever(prefRepository.findAllByUserId(any())).thenReturn(emptyList())
        whenever(contactResolver.resolveVerifiedContacts(any())).thenReturn(
            UserContactResolver.ContactInfo(null, null),
        )
        whenever(pushEndpointService.hasActiveEndpoints(any())).thenReturn(false)
    }

    @Test
    fun `preferences reflect opt-out`() {
        // Stage 5 — service now batch-loads all opt-outs in one query via
        // findAllByUserId rather than per-category existsByUserIdAndCategory.
        whenever(optOutRepository.findAllByUserId(user.id!!))
            .thenReturn(listOf(NotificationCategoryOptOut(user = user, category = SuppressionCategory.REBOOK_REMINDERS)))

        val prefs = service.getPreferences(user)
        assertFalse(prefs.rebookReminders)
    }

    @Test
    fun `toggle opt-out on`() {
        whenever(optOutRepository.findByUserIdAndCategory(user.id!!, SuppressionCategory.REBOOK_REMINDERS))
            .thenReturn(null)
        whenever(optOutRepository.existsByUserIdAndCategory(user.id!!, SuppressionCategory.REBOOK_REMINDERS))
            .thenReturn(false)
        whenever(optOutRepository.save(any<NotificationCategoryOptOut>())).thenAnswer { it.arguments[0] }

        service.updatePreferences(user, com.qleex.notifications.dto.UpdateNotificationPreferencesDto(rebookReminders = false))

        verify(optOutRepository).save(argThat<NotificationCategoryOptOut> {
            this.category == SuppressionCategory.REBOOK_REMINDERS && this.user.id == user.id
        })
    }

    @Test
    fun `toggle opt-out off`() {
        val existing = NotificationCategoryOptOut(user = user, category = SuppressionCategory.REBOOK_REMINDERS)
        whenever(optOutRepository.findByUserIdAndCategory(user.id!!, SuppressionCategory.REBOOK_REMINDERS))
            .thenReturn(existing)
        whenever(optOutRepository.existsByUserIdAndCategory(user.id!!, SuppressionCategory.REBOOK_REMINDERS))
            .thenReturn(true)

        service.updatePreferences(user, com.qleex.notifications.dto.UpdateNotificationPreferencesDto(rebookReminders = true))

        verify(optOutRepository).delete(existing)
    }
}
