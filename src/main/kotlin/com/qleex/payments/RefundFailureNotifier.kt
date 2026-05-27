package com.qleex.payments

import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.payments.entity.Refund
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

/**
 * Best-effort staff notification for provider-side refund failures. Wires the
 * `refund-failed-support` template (previously a dead send path —
 * `LifecycleEmailService.sendRefundFailed` had zero callers).
 *
 * Fires from `PaymentRefundService` after BOTH FAILED branches (full and
 * partial refund flows). Any send failure is logged and swallowed —
 * the refund's `RefundStatus.FAILED` row in the database is the durable
 * record; the email is just an operational signal that lets staff act
 * within the same shift instead of waiting for the daily reconciliation
 * report.
 *
 * Recipients: all active SUPPORT + SUPER_ADMIN users with a verified email
 * identity. Matches the same pattern used by [com.qleex.support.TicketDigestScheduler]
 * and [com.qleex.support.SupportTicketService] urgent-ticket broadcast.
 */
@Service
class RefundFailureNotifier(
    private val lifecycleEmailService: LifecycleEmailService,
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    @Value("\${app.payments.refund-failure-cta-base:https://admin.qleex.com/payments/refunds}")
    private val ctaBase: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun notifyFailure(refund: Refund, providerError: String?) {
        val payment = refund.payment
        val booking = payment.booking
        val customerName = booking.client.name ?: "Клиент"
        val amount = formatRubles(payment.capturedAmountKopecks ?: payment.amountKopecks)
        val errorMessage = (providerError?.take(200)) ?: "no provider message"

        val recipients = userRepository.findByRoleIn(listOf(Role.SUPPORT, Role.SUPER_ADMIN))
            .mapNotNull { user ->
                val email = identityRepository.findAllByUserId(user.id!!)
                    .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
                    ?.providerUserId
                    ?: return@mapNotNull null
                email to user.preferredLanguage.toLocale()
            }
        if (recipients.isEmpty()) {
            log.warn("refund-failed: no SUPPORT/SUPER_ADMIN with verified email; refund {} email skipped", refund.id)
            return
        }
        val ctaUrl = "${ctaBase.trimEnd('/')}/${refund.id}"
        for ((email, locale) in recipients) {
            runCatching {
                lifecycleEmailService.sendRefundFailed(
                    to = email,
                    locale = locale,
                    paymentId = payment.id.toString(),
                    customerName = customerName,
                    amount = amount,
                    providerError = errorMessage,
                    ctaUrl = ctaUrl,
                )
            }.onFailure { ex ->
                // Phase A3 — mask email PII per 152-ФЗ before logging to
                // Sentry/Loki aggregators (raw plaintext был утечкой).
                log.warn(
                    "refund-failed: send to {} failed: {}",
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
