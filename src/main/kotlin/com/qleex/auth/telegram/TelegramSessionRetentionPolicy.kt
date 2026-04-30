package com.qleex.auth.telegram

import com.qleex.retention.RetentionPolicy
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * 152-ФЗ rationale: `telegram_login_sessions` are short-lived (5 min
 * TTL); we hold expired rows for an extra 7-day forensics buffer to
 * cover mass-bot-abuse investigation.
 *
 * Default: 7 days. Override via `app.auth.retention.telegram-session-days`.
 */
@Component
class TelegramSessionRetentionPolicy(
    private val cleanupService: TelegramSessionCleanupService,
    @Value("\${app.auth.retention.telegram-session-days:7}") private val retentionDays: Long,
) : RetentionPolicy {

    override val name: String = "telegram_login_sessions"

    override fun cleanup(now: Instant): Int =
        cleanupService.deleteCreatedBefore(now.minus(retentionDays, ChronoUnit.DAYS))
}
