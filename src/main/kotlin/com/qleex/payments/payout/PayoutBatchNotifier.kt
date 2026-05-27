package com.qleex.payments.payout

import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

/**
 * Best-effort staff notification when a payout batch completes. Wires the
 * `payout-batch-complete-admin` template (previously a dead send path —
 * `LifecycleEmailService.sendPayoutBatchComplete` had zero callers).
 *
 * Fires from [PayoutService.processEligiblePayouts] AFTER the batch loop
 * finishes, so the counts reflect terminal outcomes (SUCCEEDED + FAILED
 * + still-PENDING — the last category is unusual but possible if the
 * provider returned 202-style "queued" without a synchronous result).
 *
 * Suppressed when the batch is empty (`processed == 0`) to avoid spamming
 * admins during low-traffic windows.
 *
 * Recipients: all active SUPER_ADMIN users with a verified email. ADMIN
 * intentionally excluded — payouts are a finance-ops signal, not a
 * day-to-day moderation noise.
 */
@Service
class PayoutBatchNotifier(
    private val lifecycleEmailService: LifecycleEmailService,
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    @Value("\${app.payouts.batch-cta-url:https://admin.qleex.com/payouts}")
    private val ctaUrl: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun notifyComplete(processed: Int, succeeded: Int, failed: Int, totalAmountKopecks: Long) {
        if (processed == 0) return

        val recipients = userRepository.findByRoleIn(listOf(Role.SUPER_ADMIN))
            .mapNotNull { user ->
                val email = identityRepository.findAllByUserId(user.id!!)
                    .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
                    ?.providerUserId
                    ?: return@mapNotNull null
                email to user.preferredLanguage.toLocale()
            }
        if (recipients.isEmpty()) {
            log.warn("payout-batch-complete: no SUPER_ADMIN with verified email; notification dropped")
            return
        }
        val amount = formatRubles(totalAmountKopecks)
        for ((email, locale) in recipients) {
            runCatching {
                lifecycleEmailService.sendPayoutBatchComplete(
                    to = email,
                    locale = locale,
                    processedCount = processed.toLong(),
                    succeededCount = succeeded.toLong(),
                    failedCount = failed.toLong(),
                    totalAmountFormatted = amount,
                    ctaUrl = ctaUrl,
                )
            }.onFailure { ex ->
                // Phase A3 — mask email PII per 152-ФЗ before logging.
                log.warn(
                    "payout-batch-complete: send to {} failed: {}",
                    com.qleex.notifications.contact.PiiMasker.maskEmail(email),
                    ex.message,
                )
            }
        }
    }

    private fun formatRubles(kopecks: Long): String {
        val rubles = kopecks / 100
        val cents = kopecks % 100
        return if (cents == 0L) "$rubles ₽" else "$rubles,${cents.toString().padStart(2, '0')} ₽"
    }
}
