package com.qleex.support

import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.support.enums.TicketSeverity
import com.qleex.support.enums.TicketStatus
import com.qleex.support.repository.SupportTicketRepository
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Phase D — daily digest of the support ticket queue. Runs at 08:00 server
 * time (Europe/Moscow), one hour BEFORE the admin moderation digest, so
 * support inboxes are primed for the day before admin coordination.
 *
 * Recipients: every active SUPPORT or SUPER_ADMIN user with a verified
 * email identity. ADMIN role intentionally excluded (admin has their own
 * moderation digest; doubling up would create alert fatigue).
 *
 * Counts are STUB right now — the SupportTicketService doesn't yet expose
 * count-by-status / count-urgent / count-sla-risk repository queries.
 * When the ticketing service lands those, replace the `0L` stubs with
 * real queries. Until then the scheduler is disabled by default via
 * `app.support.ticket-digest.enabled=false`.
 */
@Component
@ConditionalOnProperty(name = ["app.support.ticket-digest.enabled"], havingValue = "true")
class TicketDigestScheduler(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val lifecycleEmailService: LifecycleEmailService,
    private val ticketRepository: SupportTicketRepository,
    private val clock: Clock,
    @Value("\${app.support.ticket-digest.cta-url:https://support.qleex.com/tickets}") private val ctaUrl: String,
    // SLA threshold for "this ticket is at risk" — currently 24h hard-coded
    // per product spec; exposed as a property so a future support-ops tuning
    // doesn't require redeploy.
    @Value("\${app.support.ticket-digest.sla-risk-hours:24}") private val slaRiskHours: Long = 24,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 8 * * *", zone = "Europe/Moscow")
    fun sendDigest() {
        val openCount = countOpen()
        val urgentCount = countUrgent()
        val slaRiskCount = countSlaRisk()
        val unassignedCount = countUnassigned()

        if (openCount == 0L && urgentCount == 0L && slaRiskCount == 0L && unassignedCount == 0L) {
            log.info("ticket-digest: queue empty, skipping send")
            return
        }

        // Targeted SQL — previously `findAll().filter` loaded the whole user
        // table into JVM heap once per day, irrespective of how many had the
        // SUPPORT / SUPER_ADMIN role. The new `findByRoleIn` filters at the
        // database layer.
        val recipients = userRepository.findByRoleIn(listOf(Role.SUPPORT, Role.SUPER_ADMIN))
            .mapNotNull { user ->
                val email = identityRepository.findAllByUserId(user.id!!)
                    .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
                    ?.providerUserId
                email?.let { it to user.preferredLanguage }
            }

        if (recipients.isEmpty()) {
            log.warn("ticket-digest: no SUPPORT or SUPER_ADMIN with verified email; digest dropped")
            return
        }

        for ((email, lang) in recipients) {
            runCatching {
                lifecycleEmailService.sendTicketQueueDigest(
                    to = email,
                    locale = lang.toLocale(),
                    openCount = openCount,
                    urgentCount = urgentCount,
                    slaRiskCount = slaRiskCount,
                    unassignedCount = unassignedCount,
                    ctaUrl = ctaUrl,
                )
            }.onFailure { ex ->
                // Phase A3 — mask email PII per 152-ФЗ.
                log.warn(
                    "ticket-digest: send to {} failed: {}",
                    com.qleex.notifications.contact.PiiMasker.maskEmail(email),
                    ex.message,
                )
            }
        }
        log.info(
            "ticket-digest: sent to {} support/super-admin(s); open={} urgent={} slaRisk={} unassigned={}",
            recipients.size, openCount, urgentCount, slaRiskCount, unassignedCount,
        )
    }

    // ─── Real count queries (2026-05-24) ───────────────────────────────
    //
    // Previously these returned `0L` because the count methods on
    // SupportTicketRepository didn't exist yet — the digest always reported
    // an empty queue and skipped send. The repository now exposes the four
    // methods these need.
    //
    // ACTIVE = OPEN ∪ IN_PROGRESS. CLOSED + RESOLVED are terminal and
    // shouldn't show in a "needs attention" digest.
    private val activeStatuses = listOf(TicketStatus.OPEN, TicketStatus.IN_PROGRESS)

    private fun countOpen(): Long = ticketRepository.countByStatusIn(activeStatuses)

    private fun countUrgent(): Long = ticketRepository.countByStatusInAndSeverityIn(
        activeStatuses,
        listOf(TicketSeverity.URGENT, TicketSeverity.SAFETY),
    )

    private fun countSlaRisk(): Long = ticketRepository.countByStatusAndCreatedAtBefore(
        TicketStatus.OPEN,
        Instant.now(clock).minus(Duration.ofHours(slaRiskHours)),
    )

    private fun countUnassigned(): Long = ticketRepository.countByStatusAndAssignedToIsNull(TicketStatus.OPEN)
}
