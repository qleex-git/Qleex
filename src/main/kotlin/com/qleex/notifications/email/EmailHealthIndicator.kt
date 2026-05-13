package com.qleex.notifications.email

import com.qleex.notifications.repository.EmailSuppressionRepository
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.notifications.unsubscribe.UnsubscribeProperties
import org.slf4j.LoggerFactory
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.HealthIndicator
import org.springframework.stereotype.Component

/**
 * Surfaces email-pipeline readiness on `/actuator/health/email`. Single-endpoint
 * green-light for ops + uptime monitor.
 *
 * Five checks, in cost order (cheapest first — health probes fire every 5s
 * via the load balancer; we must not call Postbox HEAD on every probe):
 *
 *   1. Postbox access-key / secret-key configured.
 *   2. Postbox webhook HMAC secret configured.
 *   3. Postbox default-from address configured + plausible.
 *   4. EmailSuppressionRepository reachable (sub-ms COUNT(*) on indexed table).
 *   5. `app.unsubscribe.secret` non-blank (the email-revert HMAC key —
 *      EmailManagementService.init also enforces this when management is
 *      enabled; here we surface it on the health endpoint regardless of flag
 *      so ops sees "you SHOULD set this before flipping the flag").
 *
 * DOWN when any cheap check fails — operator alerts on `email: DOWN` to catch
 * misconfiguration BEFORE the first user-visible failure.
 *
 * Postbox API auth is NOT checked from this method — it would generate a
 * baseline ~1 req/s of HEAD calls against `postbox.cloud.yandex.net` for the
 * lifetime of the cluster. The EmailCanaryScheduler (every 15 min, full
 * end-to-end) gives the auth + DNS + DKIM signal instead.
 */
@Component("email")
class EmailHealthIndicator(
    private val postboxProperties: PostboxProperties,
    private val suppressionRepository: EmailSuppressionRepository,
    private val unsubscribeProperties: UnsubscribeProperties,
    private val managementProperties: EmailManagementProperties,
) : HealthIndicator {
    private val log = LoggerFactory.getLogger(EmailHealthIndicator::class.java)

    override fun health(): Health {
        val accessKeySet = postboxProperties.accessKey.isNotBlank()
        val secretKeySet = postboxProperties.secretKey.isNotBlank()
        val webhookSecretSet = postboxProperties.webhookSecret.isNotBlank()
        val fromConfigured = postboxProperties.defaultFromAddress.contains("@")
        val managementSecretSet = !managementProperties.enabled || unsubscribeProperties.secret.isNotBlank()

        val suppressionReachable = try {
            // `existsByEmail` fires `SELECT 1 ... WHERE email = ? LIMIT 1` against the PK
            // index — sub-ms regardless of suppression-list size. `count()` here would
            // full-scan the table on every probe (Postgres COUNT(*) does NOT short-circuit
            // on a PK index), which adds up at >100K rows × 5s probe cadence × node count.
            suppressionRepository.existsByEmail("__healthcheck_never_exists__")
            true
        } catch (e: Exception) {
            log.warn("EmailHealthIndicator: suppression repo unreachable: {}", e.message)
            false
        }

        val allOk = accessKeySet && secretKeySet && webhookSecretSet && fromConfigured &&
            managementSecretSet && suppressionReachable
        val builder = if (allOk) Health.up() else Health.down()

        return builder
            .withDetail("postboxAccessKey", if (accessKeySet) "set" else "MISSING")
            .withDetail("postboxSecretKey", if (secretKeySet) "set" else "MISSING")
            .withDetail("postboxWebhookSecret", if (webhookSecretSet) "set" else "MISSING")
            .withDetail("fromAddress", if (fromConfigured) postboxProperties.defaultFromAddress else "INVALID")
            .withDetail("suppressionRepo", if (suppressionReachable) "reachable" else "UNREACHABLE")
            .withDetail("managementEnabled", managementProperties.enabled)
            .withDetail("managementSecret", if (managementSecretSet) "ok" else "MISSING_REQUIRED")
            .build()
    }
}
