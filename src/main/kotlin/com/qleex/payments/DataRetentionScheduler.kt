package com.qleex.payments

import com.qleex.auth.otp.OtpCodeCleanupService
import com.qleex.auth.telegram.TelegramSessionCleanupService
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.payments.webhook.WebhookEventRepository
import com.qleex.users.RefreshTokenCleanupService
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Чистит таблицы, в которых хранятся PII / короткоживущие credentials.
 *
 * **152-ФЗ обоснование** (см. docs/fiscalization.md):
 * - `otp_codes` — содержат identifier (phone/email) → PII; rate-limit окно 10 мин,
 *   forensics-window 7 дней — этого достаточно для расследования mass-OTP-abuse.
 * - `telegram_login_sessions` — короткие токены (5 мин TTL); 7 дней — буфер для аудита.
 * - `refresh_tokens` — после `expires_at` бесполезны, держать нельзя (хранение PII без основания).
 * - `webhook_events` — successful: 30д (PCI-DSS-style); dead-letter: 90д (forensics).
 *
 * Каждая cleanup-service имеет свой @Transactional, так что лямбда executor.execute может
 * не иметь общей транзакции — bulk-deletes изолированы.
 */
@Component
class DataRetentionScheduler(
    private val webhookEventRepository: WebhookEventRepository,
    private val otpCodeCleanupService: OtpCodeCleanupService,
    private val telegramSessionCleanupService: TelegramSessionCleanupService,
    private val refreshTokenCleanupService: RefreshTokenCleanupService,
    private val executor: ScheduledJobExecutor,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    @Value("\${app.payments.retention.webhook-events-days:30}") private val webhookRetentionDays: Long,
    @Value("\${app.payments.retention.dead-letter-days:90}") private val deadLetterRetentionDays: Long,
    @Value("\${app.auth.retention.otp-days:7}") private val otpRetentionDays: Long,
    @Value("\${app.auth.retention.telegram-session-days:7}") private val telegramSessionRetentionDays: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "\${app.payments.retention.cron:0 0 3 * * *}") // 03:00 daily by default
    fun cleanup() {
        executor.execute(
            JobConfig(
                name = "data-retention",
                lockLease = Duration.ofHours(1),
                jobCategory = JobCategory.RETENTION,
                batchSize = 1000,
                failureMode = FailureMode.FAIL_FAST,
            ),
        ) {
            val now = Instant.now(clock)
            val webhookCutoff = now.minus(webhookRetentionDays, ChronoUnit.DAYS)
            val deadLetterCutoff = now.minus(deadLetterRetentionDays, ChronoUnit.DAYS)
            val otpCutoff = now.minus(otpRetentionDays, ChronoUnit.DAYS)
            val telegramSessionCutoff = now.minus(telegramSessionRetentionDays, ChronoUnit.DAYS)

            // webhook_events handled inline — repository deletes already use @Modifying queries
            // wrapped via Spring Data's transactional support (see WebhookEventRepository).
            val deletedSuccess = webhookEventRepository.deleteSuccessfulProcessedBefore(webhookCutoff)
            val deletedDeadLetter = webhookEventRepository.deleteFailedProcessedBefore(deadLetterCutoff)
            // PII-bearing tables → through dedicated cleanup services with own @Transactional.
            val deletedOtp = otpCodeCleanupService.deleteCreatedBefore(otpCutoff)
            val deletedTgSessions = telegramSessionCleanupService.deleteCreatedBefore(telegramSessionCutoff)
            val deletedRefreshTokens = refreshTokenCleanupService.deleteExpired()

            if (deletedSuccess + deletedDeadLetter + deletedOtp + deletedTgSessions + deletedRefreshTokens > 0) {
                log.info(
                    "Data retention: webhook(success={}, dead_letter={}), otp_codes={}, telegram_sessions={}, refresh_tokens={}",
                    deletedSuccess, deletedDeadLetter, deletedOtp, deletedTgSessions, deletedRefreshTokens,
                )
            }

            meterRegistry.counter("cleanup.deleted_count", "table", "webhook_events", "type", "success")
                .increment(deletedSuccess.toDouble())
            meterRegistry.counter("cleanup.deleted_count", "table", "webhook_events", "type", "dead_letter")
                .increment(deletedDeadLetter.toDouble())
            meterRegistry.counter("cleanup.deleted_count", "table", "otp_codes", "type", "expired")
                .increment(deletedOtp.toDouble())
            meterRegistry.counter("cleanup.deleted_count", "table", "telegram_login_sessions", "type", "expired")
                .increment(deletedTgSessions.toDouble())
            meterRegistry.counter("cleanup.deleted_count", "table", "refresh_tokens", "type", "expired")
                .increment(deletedRefreshTokens.toDouble())
        }
    }
}
