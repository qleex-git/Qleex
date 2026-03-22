package com.qleex.notifications.preferences

import com.qleex.notifications.contact.PiiMasker
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.dto.ChannelPreferenceDto
import com.qleex.notifications.dto.NotificationPreferencesDto
import com.qleex.notifications.dto.UpdateNotificationPreferencesDto
import com.qleex.notifications.entity.NotificationPreference
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.push.PushEndpointService
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.retention.entity.NotificationCategoryOptOut
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

@Service
class NotificationPreferenceService(
    private val repository: NotificationPreferenceRepository,
    private val contactResolver: UserContactResolver,
    private val pushEndpointService: PushEndpointService,
    private val optOutRepository: NotificationCategoryOptOutRepository,
) {
    fun getPreferences(user: User): NotificationPreferencesDto {
        val userId = user.id!!
        val prefs = repository.findAllByUserId(userId)
        val contacts = contactResolver.resolveVerifiedContacts(userId)

        val emailPref = prefs.firstOrNull { it.channel == NotificationChannel.EMAIL }
        val smsPref = prefs.firstOrNull { it.channel == NotificationChannel.SMS }
        val pushPref = prefs.firstOrNull { it.channel == NotificationChannel.PUSH }

        val hasEmail = contacts.email != null
        val hasPhone = contacts.phone != null
        val hasTelegram = user.telegramClientChatId != null || user.telegramMasterChatId != null
        val hasPush = pushEndpointService.hasActiveEndpoints(userId)

        val rebookOptedOut = optOutRepository.existsByUserIdAndCategory(userId, SuppressionCategory.REBOOK_REMINDERS)

        return NotificationPreferencesDto(
            telegram = ChannelPreferenceDto(
                enabled = hasTelegram,
                available = hasTelegram,
                editable = false,
                contactMasked = null,
            ),
            email = ChannelPreferenceDto(
                enabled = if (hasEmail) emailPref?.enabled ?: true else false,
                available = hasEmail,
                editable = hasEmail,
                contactMasked = contacts.email?.let { PiiMasker.maskEmail(it) },
            ),
            sms = ChannelPreferenceDto(
                enabled = if (hasPhone) smsPref?.enabled ?: false else false,
                available = hasPhone,
                editable = hasPhone,
                contactMasked = contacts.phone?.let { PiiMasker.maskPhone(it) },
            ),
            push = ChannelPreferenceDto(
                enabled = if (hasPush) pushPref?.enabled ?: true else false,
                available = hasPush,
                editable = hasPush,
                contactMasked = null,
            ),
            rebookReminders = !rebookOptedOut,
        )
    }

    @Transactional
    fun updatePreferences(user: User, dto: UpdateNotificationPreferencesDto): NotificationPreferencesDto {
        val userId = user.id!!
        val contacts = contactResolver.resolveVerifiedContacts(userId)

        if (dto.email != null && contacts.email != null) {
            upsertPreference(user, NotificationChannel.EMAIL, dto.email)
        }
        if (dto.sms != null && contacts.phone != null) {
            upsertPreference(user, NotificationChannel.SMS, dto.sms)
        }
        if (dto.push != null && pushEndpointService.hasActiveEndpoints(userId)) {
            upsertPreference(user, NotificationChannel.PUSH, dto.push)
        }

        if (dto.rebookReminders != null) {
            toggleCategoryOptOut(user, SuppressionCategory.REBOOK_REMINDERS, !dto.rebookReminders)
        }

        return getPreferences(user)
    }

    fun isChannelEnabled(userId: UUID, channel: NotificationChannel): Boolean {
        val pref = repository.findByUserIdAndChannel(userId, channel)
        return when (channel) {
            NotificationChannel.EMAIL -> pref?.enabled ?: true   // default ON
            NotificationChannel.SMS -> pref?.enabled ?: false     // default OFF
            NotificationChannel.TELEGRAM -> true                  // always on (not stored)
            NotificationChannel.PUSH -> pref?.enabled ?: true     // default ON
        }
    }

    private fun toggleCategoryOptOut(user: User, category: SuppressionCategory, optOut: Boolean) {
        val existing = optOutRepository.findByUserIdAndCategory(user.id!!, category)
        if (optOut && existing == null) {
            optOutRepository.save(NotificationCategoryOptOut(user = user, category = category))
        } else if (!optOut && existing != null) {
            optOutRepository.delete(existing)
        }
    }

    private fun upsertPreference(user: User, channel: NotificationChannel, enabled: Boolean) {
        val existing = repository.findByUserIdAndChannel(user.id!!, channel)
        if (existing != null) {
            existing.enabled = enabled
            existing.updatedAt = Instant.now()
            repository.save(existing)
        } else {
            repository.save(
                NotificationPreference(
                    user = user,
                    channel = channel,
                    enabled = enabled,
                )
            )
        }
    }
}
