package com.qleex.notifications

import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Single point of integration for the `security-incident-admin` template
 * (previously a dead send path — `LifecycleEmailService.sendSecurityIncident`
 * had zero callers). Any code path that detects a security-critical
 * invariant break can call [notify] without taking on the user-lookup +
 * recipient-resolution boilerplate.
 *
 * Fires from:
 *  - [com.qleex.audit.chain.AuditChainHealthGauge] when RLS / force-RLS /
 *    chain trigger have been disabled (tamper-evidence layer compromised).
 *  - Other gauges may add `notify(...)` calls; the [incidentKey] dedup
 *    window prevents alert storms when the same condition persists across
 *    consecutive poll cycles.
 *
 * Recipients: all active SUPER_ADMIN users with a verified email identity.
 * ADMIN role intentionally excluded — security incidents must reach the
 * smallest possible set of accountable principals.
 *
 * Dedup: same [incidentKey] within [dedupWindow] is suppressed. Reset on
 * JVM restart (in-memory map). The matching Prometheus alert
 * `EmailSecurityIncidentSilenced` would catch the rare case where an
 * incident fires but no email arrives.
 */
@Service
class SecurityIncidentNotifier(
    private val lifecycleEmailService: LifecycleEmailService,
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val clock: Clock,
    @Value("\${app.security.incident-cta-base:https://admin.qleex.com/security/incidents}")
    private val ctaBase: String,
    @Value("\${app.security.incident-dedup-minutes:60}")
    private val dedupWindowMinutes: Long = 60,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val lastSentByKey = ConcurrentHashMap<String, Instant>()
    private val dedupWindow: Duration get() = Duration.ofMinutes(dedupWindowMinutes)

    /**
     * @param incidentKey stable identifier for dedup (e.g. "audit-chain-rls-disabled");
     *   same key within [dedupWindow] is suppressed.
     * @param incidentType short tag rendered in the email subject + Postbox tag.
     * @param severity human-readable severity label (e.g. "CRITICAL", "HIGH").
     * @param detectedAt when the condition was observed.
     */
    fun notify(
        incidentKey: String,
        incidentType: String,
        severity: String,
        detectedAt: Instant,
    ) {
        val now = Instant.now(clock)
        val previous = lastSentByKey[incidentKey]
        if (previous != null && Duration.between(previous, now) < dedupWindow) {
            log.debug("security-incident: '{}' deduped ({} since last send)", incidentKey, Duration.between(previous, now))
            return
        }

        val recipients = userRepository.findByRoleIn(listOf(Role.SUPER_ADMIN))
            .mapNotNull { user ->
                val email = identityRepository.findAllByUserId(user.id!!)
                    .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
                    ?.providerUserId
                    ?: return@mapNotNull null
                email to user.preferredLanguage.toLocale()
            }
        if (recipients.isEmpty()) {
            log.warn("security-incident '{}': no SUPER_ADMIN with verified email; notification dropped", incidentKey)
            return
        }
        val ctaUrl = "${ctaBase.trimEnd('/')}/$incidentKey"
        for ((email, locale) in recipients) {
            runCatching {
                lifecycleEmailService.sendSecurityIncident(
                    to = email,
                    locale = locale,
                    incidentType = incidentType,
                    severity = severity,
                    detectedAt = detectedAt,
                    ctaUrl = ctaUrl,
                )
            }.onFailure { ex ->
                // Phase A3 — mask email PII per 152-ФЗ.
                log.warn(
                    "security-incident '{}': send to {} failed: {}",
                    incidentKey,
                    com.qleex.notifications.contact.PiiMasker.maskEmail(email),
                    ex.message,
                )
            }
        }
        // Only mark sent AFTER at least one mail attempt was made — if no
        // recipient was found, leave the dedup slot empty so the next cycle
        // retries (operator may add an admin email between cycles).
        lastSentByKey[incidentKey] = now
    }
}
