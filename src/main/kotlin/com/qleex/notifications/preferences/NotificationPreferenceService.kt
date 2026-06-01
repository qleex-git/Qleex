package com.qleex.notifications.preferences

import com.qleex.common.exception.BusinessRuleException
import com.qleex.notifications.contact.PiiMasker
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.dto.ChannelPreferenceDto
import com.qleex.notifications.dto.NotificationPreferencesDto
import com.qleex.notifications.dto.QuietHoursDto
import com.qleex.notifications.dto.UpdateNotificationPreferencesDto
import com.qleex.notifications.entity.NotificationPreference
import com.qleex.notifications.entity.UserNotificationSettings
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.push.PushEndpointService
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.notifications.repository.UserNotificationSettingsRepository
import com.qleex.retention.entity.NotificationCategoryOptOut
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.UUID

@Service
class NotificationPreferenceService(
    private val repository: NotificationPreferenceRepository,
    private val contactResolver: UserContactResolver,
    private val pushEndpointService: PushEndpointService,
    private val optOutRepository: NotificationCategoryOptOutRepository,
    // Stage 5 — V71 user-level quiet-hours singleton.
    private val settingsRepository: UserNotificationSettingsRepository,
    // Batch-11 / F85 convention — wall-clock reads via injected Clock so
    // tests can fix the `updatedAt` timestamps deterministically. Closes
    // Stage-5 reviewer MEDIUM (was 3x bare Instant.now() in this service).
    private val clock: java.time.Clock,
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

        // Stage 5 — load every existing opt-out row in one query; surface
        // ALL six SuppressionCategory values in the categories Map (default
        // true = "enabled / not opted-out") so the FE can render the full
        // toggle list regardless of which rows exist in DB.
        val optedOutCategories: Set<SuppressionCategory> =
            optOutRepository.findAllByUserId(userId).map { it.category }.toSet()
        val categories: Map<SuppressionCategory, Boolean> = SuppressionCategory.entries
            .associateWith { it !in optedOutCategories }

        // Stage 5 — user-level quiet-hours row. Null when user never set
        // them OR any of the three columns is null (atomic CHECK in V71
        // ensures all-or-none, but the Kotlin type system can't see that
        // — destructure explicitly to drop `!!` per review LOW fix).
        val quietHours: QuietHoursDto? = settingsRepository.findByUserId(userId)
            ?.let { s ->
                val start = s.quietHoursStart
                val end = s.quietHoursEnd
                val tz = s.quietHoursTz
                if (start != null && end != null && tz != null) {
                    QuietHoursDto(start = start.format(HH_MM), end = end.format(HH_MM), timezone = tz)
                } else {
                    null
                }
            }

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
            // Legacy mirror — simplified per iteration-1 reviewer feedback
            // (was double-negation).
            rebookReminders = categories.getOrDefault(SuppressionCategory.REBOOK_REMINDERS, true),
            quietHours = quietHours,
            categories = categories,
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

        // Stage 5 — partial update for category opt-outs. `categories` takes
        // precedence when both legacy `rebookReminders` and the new map are
        // sent in the same body (plan §STAGE 5 backwards-compat invariant).
        val categoryUpdates: Map<SuppressionCategory, Boolean>? = dto.categories
            ?: dto.rebookReminders?.let { mapOf(SuppressionCategory.REBOOK_REMINDERS to it) }
        categoryUpdates?.forEach { (category, enabled) ->
            toggleCategoryOptOut(user, category, optOut = !enabled)
        }

        // Stage 5 — quiet-hours atomic update.
        if (dto.clearQuietHours == true) {
            settingsRepository.findByUserId(userId)?.let {
                it.quietHoursStart = null
                it.quietHoursEnd = null
                it.quietHoursTz = null
                it.updatedAt = Instant.now(clock)
                settingsRepository.save(it)
            }
        } else if (dto.quietHours != null) {
            applyQuietHours(user, dto.quietHours)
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

    private fun applyQuietHours(user: User, dto: QuietHoursDto) {
        val start = parseTime(dto.start, "start")
        val end = parseTime(dto.end, "end")
        val tz = try {
            ZoneId.of(dto.timezone)
        } catch (e: DateTimeException) {
            throw BusinessRuleException("Неизвестный часовой пояс: ${dto.timezone}")
        }
        val existing = settingsRepository.findByUserId(user.id!!)
        if (existing != null) {
            existing.quietHoursStart = start
            existing.quietHoursEnd = end
            existing.quietHoursTz = tz.id
            existing.updatedAt = Instant.now(clock)
            settingsRepository.save(existing)
        } else {
            settingsRepository.save(
                UserNotificationSettings(
                    userId = user.id!!,
                    user = user,
                    quietHoursStart = start,
                    quietHoursEnd = end,
                    quietHoursTz = tz.id,
                ),
            )
        }
    }

    private fun parseTime(raw: String, field: String): LocalTime = try {
        LocalTime.parse(raw, HH_MM)
    } catch (e: DateTimeParseException) {
        throw BusinessRuleException("Неверный формат времени для $field (ожидается HH:mm): $raw")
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
            existing.updatedAt = Instant.now(clock)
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

    private companion object {
        private val HH_MM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
