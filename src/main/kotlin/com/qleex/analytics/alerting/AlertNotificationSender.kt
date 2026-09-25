package com.qleex.analytics.alerting

import com.qleex.bot.TelegramBotClient
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Component

/**
 * Sends alert notifications to admin Telegram chat IDs.
 *
 * Delivery contract:
 * - Incident persisted BEFORE notification attempt (state machine saves first)
 * - NEW/ESCALATED/DOWNGRADED/RESOLVED → notify; UNCHANGED → never
 * - notificationAttempts tracks cumulative failed attempts across lifecycle
 * - notificationSentAt tracks LAST successful send (any transition)
 * - recoverySentAt tracks recovery notification specifically
 * - Max retries: after maxNotificationRetries → stop, log ERROR
 * - Partial multi-chat: if ANY succeeds → mark sent; if ANY fails → increment attempts + WARN
 */
@Component
class AlertNotificationSender(
    @Qualifier("clientBotClient") private val clientBot: TelegramBotClient,
    private val props: AlertingProperties,
    private val repository: AlertIncidentRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun send(transition: AlertTransition, incident: AlertIncident) {
        if (transition == AlertTransition.UNCHANGED) return
        if (props.adminChatIds.isEmpty()) return
        if (incident.notificationAttempts >= props.maxNotificationRetries) {
            log.error(
                "Alert '{}' exhausted notification retries ({})",
                incident.indicatorName, props.maxNotificationRetries,
            )
            return
        }

        val text = formatMessage(transition, incident)
        var anySuccess = false
        for (chatId in props.adminChatIds) {
            // sendMessage reports failure by its return value — it never throws. Treating
            // "no exception" as success marked every incident notified even when Telegram
            // was down, so the notificationAttempts retry never ran.
            if (clientBot.sendMessage(chatId, text)) {
                anySuccess = true
            } else {
                log.warn("Failed to send alert to chatId={}", chatId)
            }
        }

        if (anySuccess) {
            incident.notificationSentAt = java.time.Instant.now()
            if (transition == AlertTransition.RESOLVED) {
                incident.recoverySentAt = java.time.Instant.now()
            }
        } else {
            incident.notificationAttempts++
        }
        repository.save(incident)
    }

    private fun formatMessage(transition: AlertTransition, incident: AlertIncident): String {
        val emoji = when (transition) {
            AlertTransition.NEW -> "\uD83D\uDD34"          // 🔴
            AlertTransition.ESCALATED -> "⬆\uFE0F\uD83D\uDD34" // ⬆️🔴
            AlertTransition.DOWNGRADED -> "⬇\uFE0F\uD83D\uDFE1" // ⬇️🟡
            AlertTransition.RESOLVED -> "✅"
            AlertTransition.UNCHANGED -> ""
        }
        return """$emoji <b>Alert ${transition.name}</b>
Indicator: <code>${incident.indicatorName}</code>
Severity: ${incident.severity}
Value: ${incident.currentValue} (threshold: ${incident.threshold})
Since: ${incident.startedAt}""".trimIndent()
    }
}
