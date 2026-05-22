package com.qleex.admin

import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.util.Locale

/**
 * Phase C+ part 4 — daily digest of items waiting in the moderation queue.
 * Runs at 09:00 server time (Europe/Moscow). When the queue is empty across
 * all surfaces, the digest is suppressed (no point pinging admins).
 *
 * Recipients: every active SUPER_ADMIN user with a verified email identity.
 * (ADMIN role is intentionally NOT included — keeping the noise low at
 * scale. If broader distribution is needed, add a configured ops-list.)
 *
 * Sends through `LifecycleEmailService.sendModerationQueuePending` which
 * uses `LayoutAdminV2` + admin-tone copy. Best-effort: any individual
 * send failure logs + continues with the next recipient.
 */
@Component
class ModerationDigestScheduler(
    private val portfolioRepository: MasterPortfolioPhotoRepository,
    private val reviewRepository: ReviewRepository,
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val lifecycleEmailService: LifecycleEmailService,
    @Value("\${app.admin.moderation-digest.enabled:false}") private val enabled: Boolean,
    @Value("\${app.admin.moderation-digest.cta-url:https://admin.qleex.com/moderation}") private val ctaUrl: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Cron: 09:00 daily Europe/Moscow.
     * Field order: second minute hour day-of-month month day-of-week.
     */
    @Scheduled(cron = "0 0 9 * * *", zone = "Europe/Moscow")
    fun sendDigest() {
        if (!enabled) {
            log.debug("moderation-digest: disabled via app.admin.moderation-digest.enabled=false")
            return
        }
        val portfolioPending = countPortfolioPending()
        val reviewPending = countReviewPending()
        val masterPending = 0L // TODO: master-profile moderation queue when MASTER_REGISTRATION flag is on

        if (portfolioPending == 0L && reviewPending == 0L && masterPending == 0L) {
            log.info("moderation-digest: queue empty, skipping send")
            return
        }

        val recipients = userRepository.findAll()
            .filter { it.role == Role.SUPER_ADMIN }
            .mapNotNull { user ->
                val email = identityRepository.findAllByUserId(user.id!!)
                    .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
                    ?.providerUserId
                email?.let { it to user.preferredLanguage }
            }

        if (recipients.isEmpty()) {
            log.warn("moderation-digest: no SUPER_ADMIN with verified email found; digest dropped")
            return
        }

        for ((email, lang) in recipients) {
            runCatching {
                lifecycleEmailService.sendModerationQueuePending(
                    to = email,
                    locale = Locale.forLanguageTag(lang.name.lowercase()),
                    portfolioCount = portfolioPending,
                    reviewCount = reviewPending,
                    masterCount = masterPending,
                    ctaUrl = ctaUrl,
                )
            }.onFailure { ex ->
                log.warn("moderation-digest: send to {} failed: {}", email, ex.message)
            }
        }
        log.info(
            "moderation-digest: sent to {} super-admin(s); portfolio={} reviews={} masters={}",
            recipients.size, portfolioPending, reviewPending, masterPending,
        )
    }

    // 2026-05-22 NOTE: ModerationStatus enum currently has only APPROVED +
    // REJECTED — no PENDING state ships yet. Portfolio + reviews default to
    // APPROVED and are demoted to REJECTED if admin disagrees. When a true
    // PENDING-queue model lands (admin pre-approval before publication),
    // replace these stubs with `countByModerationStatus(PENDING)` queries.
    // Until then, the scheduler is enabled=false by default and counts 0.
    private fun countPortfolioPending(): Long = 0L

    private fun countReviewPending(): Long = 0L
}
