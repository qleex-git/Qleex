package com.qleex.notifications.dispatch

import com.qleex.notifications.dispatch.NotificationSuppressionMetrics.DropReason
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.enums.NotificationType
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.notifications.repository.UserNotificationSettingsRepository
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.DateTimeException
import java.time.ZoneId
import java.util.UUID

/**
 * Stage 5 — single chokepoint for the suppressible notification path.
 *
 * The handler / campaign caller invokes [shouldDispatch] BEFORE preparing
 * any expensive payload (renders, attachments). If the decision is [SEND],
 * the caller proceeds to invoke the compliant sender directly
 * ([EmailDeliveryService.send] / [SmsSender.sendSms] / push / telegram) —
 * preserving the eight-compliance-header / kill-switch / consent-config-set
 * invariants enforced by those senders.
 *
 * Algorithm (final ordering — iteration-2 post-review):
 *  1. **Channel-off check FIRST** — per-channel "off" is an explicit user
 *     choice. Even T1 transactional events respect it on the dispatch
 *     path. Security alerts that must override channel-off go through
 *     [LifecycleEmailService] directly (path B), never reaching dispatch.
 *  2. **Floor short-circuit** — if `type.isSuppressible == false`, send.
 *     T1 events (transactional booking / support tickets) skip category +
 *     quiet-hours; channel-off already passed.
 *  3. **Category opt-out** — `categories[suppressionCategory]=false` drops.
 *  4. **Quiet hours** — only if `type.canSuppressByQuietHours == true` AND
 *     user has a settings row with all three columns set AND `now(clock)`
 *     within `[start, end)`.
 *  5. **Send** — counter `notification.dispatch.passed{channel,type}`.
 *
 * Every drop increments `notification.suppression.dropped{reason,channel,
 * type}` via [NotificationSuppressionMetrics]. **No per-drop audit row** —
 * V25/V26 hash-chained `audit_events` cannot absorb campaign-scale volume;
 * counter is the routine signal.
 *
 * Bulk fan-out (e.g. §11.5 campaigns): use [shouldDispatchBatch] — single
 * batched queries for per-channel pref + opt-out + quiet-hours-settings.
 */
@Service
class NotificationDispatchService(
    private val clock: Clock,
    private val preferenceRepository: NotificationPreferenceRepository,
    private val settingsRepository: UserNotificationSettingsRepository,
    private val categoryOptOutRepository: NotificationCategoryOptOutRepository,
    private val metrics: NotificationSuppressionMetrics,
) {

    enum class Decision { SEND, DROP_CHANNEL_OFF, DROP_CATEGORY_OPT_OUT, DROP_QUIET_HOURS }

    /**
     * Single-recipient decision driven by raw policy params — for callers
     * that don't naturally hold a [NotificationType] (e.g. the booking
     * handler which works with `DomainEventType` names + a per-call
     * [SuppressionCategory]). The NotificationType overload below delegates
     * here.
     *
     * `typeLabel` is the counter tag — typically the event-type string for
     * dashboard correlation. Channel-pref check still happens first so the
     * algorithm ordering is identical regardless of overload.
     */
    fun shouldDispatchPolicy(
        userId: UUID,
        channel: NotificationChannel,
        isSuppressible: Boolean,
        canSuppressByQuietHours: Boolean,
        suppressionCategory: com.qleex.retention.enums.SuppressionCategory?,
        typeLabel: String,
    ): Decision {
        // 1. Channel-off (respected for all types — security alerts use path B).
        val pref = preferenceRepository.findByUserIdAndChannel(userId, channel)
        if (pref != null && !pref.enabled) {
            return dropByLabel(NotificationSuppressionMetrics.DropReason.CHANNEL_OFF, channel, typeLabel, Decision.DROP_CHANNEL_OFF)
        }
        // 2. T1 floor short-circuit.
        if (!isSuppressible) {
            metrics.recordPassedByLabel(channel, typeLabel)
            return Decision.SEND
        }
        // 3. Category opt-out.
        suppressionCategory?.let { category ->
            if (categoryOptOutRepository.existsByUserIdAndCategory(userId, category)) {
                return dropByLabel(NotificationSuppressionMetrics.DropReason.CATEGORY_OPT_OUT, channel, typeLabel, Decision.DROP_CATEGORY_OPT_OUT)
            }
        }
        // 4. Quiet hours.
        if (canSuppressByQuietHours) {
            val settings = settingsRepository.findByUserId(userId)
            if (settings != null && settings.hasQuietHours()) {
                val tz = parseZone(settings.quietHoursTz)
                if (tz != null && QuietHoursWindow.isWithinWindow(
                        clock.instant(),
                        settings.quietHoursStart!!,
                        settings.quietHoursEnd!!,
                        tz,
                    )
                ) {
                    return dropByLabel(NotificationSuppressionMetrics.DropReason.QUIET_HOURS, channel, typeLabel, Decision.DROP_QUIET_HOURS)
                }
            }
        }
        metrics.recordPassedByLabel(channel, typeLabel)
        return Decision.SEND
    }

    private fun dropByLabel(
        reason: NotificationSuppressionMetrics.DropReason,
        channel: NotificationChannel,
        typeLabel: String,
        decision: Decision,
    ): Decision {
        metrics.recordDropByLabel(reason, channel, typeLabel)
        return decision
    }

    /**
     * Single-recipient decision. Three reads max (pref + opt-out + settings);
     * each is a PK / unique-index hit.
     */
    fun shouldDispatch(userId: UUID, type: NotificationType, channel: NotificationChannel): Decision {
        // 1. Channel-off — respected for ALL types on the dispatch path,
        // including T1 (security alerts bypass dispatch entirely).
        val pref = preferenceRepository.findByUserIdAndChannel(userId, channel)
        if (pref != null && !pref.enabled) {
            return drop(DropReason.CHANNEL_OFF, channel, type, Decision.DROP_CHANNEL_OFF)
        }

        // 2. T1 floor short-circuit
        if (!type.isSuppressible) {
            metrics.recordPassed(channel, type)
            return Decision.SEND
        }

        // 3. Category opt-out
        type.suppressionCategory?.let { category ->
            if (categoryOptOutRepository.existsByUserIdAndCategory(userId, category)) {
                return drop(DropReason.CATEGORY_OPT_OUT, channel, type, Decision.DROP_CATEGORY_OPT_OUT)
            }
        }

        // 4. Quiet hours
        if (type.canSuppressByQuietHours) {
            val settings = settingsRepository.findByUserId(userId)
            if (settings != null && settings.hasQuietHours()) {
                val tz = parseZone(settings.quietHoursTz)
                if (tz != null && QuietHoursWindow.isWithinWindow(
                        clock.instant(),
                        settings.quietHoursStart!!,
                        settings.quietHoursEnd!!,
                        tz,
                    )
                ) {
                    return drop(DropReason.QUIET_HOURS, channel, type, Decision.DROP_QUIET_HOURS)
                }
            }
        }

        metrics.recordPassed(channel, type)
        return Decision.SEND
    }

    /**
     * Bulk decision for fan-out (§11.5 campaigns). Issues at most 3
     * batched queries regardless of recipient count: per-channel prefs,
     * category opt-outs (only if `type.suppressionCategory != null`), and
     * per-user quiet-hours settings (only if `type.canSuppressByQuietHours`).
     *
     * Returns a Map keyed by userId so caller can short-circuit DROP
     * recipients before payload rendering.
     */
    fun shouldDispatchBatch(
        userIds: Collection<UUID>,
        type: NotificationType,
        channel: NotificationChannel,
    ): Map<UUID, Decision> {
        if (userIds.isEmpty()) return emptyMap()

        // Batch 1 — per-channel prefs. Missing row = default-enabled (no
        // explicit opt-out) since the table is sparse pre-existing pref-rows.
        val prefsByUserId = preferenceRepository
            .findAllByUserIdInAndChannel(userIds, channel)
            .associateBy { it.user.id!! }

        // Batch 2 — category opt-outs (only fetched if relevant).
        val optedOutUserIds: Set<UUID> = type.suppressionCategory?.let { category ->
            categoryOptOutRepository
                .findAllByUserIdInAndCategory(userIds, category)
                .mapNotNull { it.user.id }
                .toSet()
        } ?: emptySet()

        // Batch 3 — quiet-hours settings (only fetched if relevant).
        val settingsByUserId = if (type.canSuppressByQuietHours) {
            settingsRepository
                .findAllByUserIdIn(userIds)
                .associateBy { it.userId }
        } else {
            emptyMap()
        }

        val now = clock.instant()
        return userIds.associateWith { userId ->
            classifyOne(userId, type, channel, prefsByUserId[userId]?.enabled, optedOutUserIds, settingsByUserId, now)
        }
    }

    private fun classifyOne(
        userId: UUID,
        type: NotificationType,
        channel: NotificationChannel,
        prefEnabled: Boolean?,
        optedOutUserIds: Set<UUID>,
        settingsByUserId: Map<UUID, com.qleex.notifications.entity.UserNotificationSettings>,
        now: java.time.Instant,
    ): Decision {
        if (prefEnabled == false) {
            return drop(DropReason.CHANNEL_OFF, channel, type, Decision.DROP_CHANNEL_OFF)
        }
        if (!type.isSuppressible) {
            metrics.recordPassed(channel, type)
            return Decision.SEND
        }
        if (type.suppressionCategory != null && userId in optedOutUserIds) {
            return drop(DropReason.CATEGORY_OPT_OUT, channel, type, Decision.DROP_CATEGORY_OPT_OUT)
        }
        if (type.canSuppressByQuietHours) {
            val settings = settingsByUserId[userId]
            if (settings != null && settings.hasQuietHours()) {
                val tz = parseZone(settings.quietHoursTz)
                if (tz != null && QuietHoursWindow.isWithinWindow(
                        now,
                        settings.quietHoursStart!!,
                        settings.quietHoursEnd!!,
                        tz,
                    )
                ) {
                    return drop(DropReason.QUIET_HOURS, channel, type, Decision.DROP_QUIET_HOURS)
                }
            }
        }
        metrics.recordPassed(channel, type)
        return Decision.SEND
    }

    private fun drop(reason: DropReason, channel: NotificationChannel, type: NotificationType, decision: Decision): Decision {
        metrics.recordDrop(reason, channel, type)
        return decision
    }

    private fun parseZone(tzId: String?): ZoneId? = try {
        tzId?.let { ZoneId.of(it) }
    } catch (e: DateTimeException) {
        // Defensive: tz was validated at write time, but a hand-edited DB row
        // could carry junk. Skip quiet-hours check rather than fail the send.
        log.warn("Invalid IANA tz in user_notification_settings: {} ({})", tzId, e.message)
        null
    }

    private companion object {
        private val log = LoggerFactory.getLogger(NotificationDispatchService::class.java)
    }
}
