package com.qleex.notifications.email

import com.qleex.common.config.AppUrlProperties
import com.qleex.common.config.CityRegistry
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import java.time.Clock
import java.time.Instant

/**
 * Spring application event published by [com.qleex.auth.AuthService] from
 * within the auth `@Transactional` boundary. Consumed by
 * [NewDeviceLoginNotifier.handle] AFTER the transaction commits — so the
 * `count(refresh_tokens)` query the listener runs sees the freshly-saved
 * RT row, AND a rolled-back login produces no ghost alert.
 *
 * Carries primitive values only — the publisher's request thread already
 * extracted everything from `HttpServletRequest` because the request
 * lifecycle ends before the async listener fires.
 */
data class NewDeviceLoginEvent(
    val user: User,
    val deviceId: String?,
    val clientIp: String?,
    val userAgent: String?,
    val geonameHeader: Long?,
)

/**
 * Sends the `new-device-login` security email when the freshly-saved refresh
 * token is the FIRST one this user has ever stored for the given `deviceId`.
 *
 * Plan §2 — wires the dead `new-device-login` template into the auth hot path.
 *
 * Hot-path discipline:
 *  - `@Async` so the auth response isn't slowed by SES SDK latency (~500 ms
 *    socket round-trip even on the happy path). `app.config.AsyncConfig` already
 *    enables Spring's task executor.
 *  - Skip-fast on every reasonable preconditon BEFORE the count query so the
 *    common case (user has no email, OAuth-only flow) does zero DB work.
 *  - Count query is a single PK-indexed COUNT(*) on `refresh_tokens` —
 *    sub-ms regardless of token-table size.
 *
 * Detection contract:
 *  - Caller invokes AFTER `saveRefreshToken` so the just-inserted row IS
 *    counted. count == 1 → first time on this device → notify.
 *    count >= 2 → recurring login on a known device → silent.
 *  - count == 0 means a race / DB consistency gap; we treat as recurring
 *    (silent) so a transient inconsistency doesn't spam alerts.
 *
 * Localisation: city name resolves via `CityRegistry.findByGeonameId` from
 * the nginx `X-Geo-City-GeonameId` header (same path
 * [com.qleex.cities.CityDetectionService] uses). When the header is absent
 * (mobile clients hitting the API directly without the nginx GeoIP module),
 * we fall back to "Местоположение неизвестно". User-Agent is parsed via a
 * lightweight substring matcher — adequate for "looks unfamiliar?" UX
 * without pulling in a 200KB UA database.
 */
@Service
class NewDeviceLoginNotifier(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val lifecycleEmailService: LifecycleEmailService,
    private val appUrlProperties: AppUrlProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    private val suspiciousActivitySignals: SuspiciousActivitySignals,
) {
    private val log = LoggerFactory.getLogger(NewDeviceLoginNotifier::class.java)

    /**
     * Spring event entry point. Composed annotations:
     *  - `@TransactionalEventListener(AFTER_COMMIT)` — only fires once the
     *    publishing transaction commits, so the `count(refresh_tokens)` query
     *    below sees the just-saved RT row. A rollback silently drops the
     *    event (no ghost security alert for a login that didn't happen).
     *  - `@Async("auditExecutor")` — bounded pool (4/8/1000, CALLER_RUNS)
     *    keeps Hikari connections from being exhausted on a login storm; an
     *    unbounded virtual-thread default would let dozens of concurrent
     *    notify tasks each hold a connection while the count query queues.
     *
     * Direct unit tests hit [notifyIfFirstLogin] directly — this method is
     * a thin adapter so the event-driven shape doesn't bloat test setup.
     */
    @Async("auditExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun handle(event: NewDeviceLoginEvent) {
        notifyIfFirstLogin(event.user, event.deviceId, event.clientIp, event.userAgent, event.geonameHeader)
    }

    /**
     * Synchronous notify — visible for direct unit tests. Production callers
     * should publish [NewDeviceLoginEvent] instead so the AFTER_COMMIT +
     * bounded-executor wrapping applies.
     *
     * Known gap: two concurrent first-time logins on the same (userId,
     * deviceId) — e.g. user submits OTP in two browser tabs racing — both
     * insert RT rows, both listeners observe count == 2, both go silent. The
     * "exactly one" detection contract trades a missed alert for a
     * never-spam guarantee. Acceptable for v1; revisit if real users report
     * missing first-device emails.
     */
    fun notifyIfFirstLogin(
        user: User,
        deviceId: String?,
        clientIp: String?,
        userAgent: String?,
        geonameHeader: Long?,
    ) {
        val userId = user.id ?: return
        if (deviceId.isNullOrBlank()) {
            recordOutcome("skipped_no_device_id")
            return
        }
        // We send to whichever verified EMAIL identity the user has. user.email is a
        // convenience read-through populated by WhoamiController for client-facing
        // payloads but not always present on internal User entities; lookup via the
        // identity table is the canonical source of truth.
        val emailIdentity = userAuthIdentityRepository
            .findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.EMAIL)
        val email = emailIdentity?.providerUserId
        if (email.isNullOrBlank()) {
            recordOutcome("skipped_no_verified_email")
            return
        }

        val count = try {
            refreshTokenRepository.countByUserIdAndDeviceId(userId, deviceId)
        } catch (e: Exception) {
            // DB blip: fail-OPEN (no email sent). A missed alert on a transient DB
            // error is preferable to a false-positive spam burst caused by a count
            // returning unexpected zero.
            log.warn("NewDeviceLoginNotifier: count query failed; skipping send. cause={}", e.message)
            recordOutcome("skipped_count_error")
            return
        }
        if (count != 1L) {
            // count == 0 → race/consistency gap (treat as recurring, silent).
            // count >= 2 → recurring login on a known device.
            recordOutcome(if (count == 0L) "skipped_count_zero_race" else "skipped_recurring_device")
            return
        }

        val deviceLabel = parseUserAgentLabel(userAgent)
        val locationLabel = resolveLocationLabel(geonameHeader, clientIp)
        // The CTA URL is the place the user lands when they decide "это был не я".
        // /profile/security exposes "force log out everywhere" (PR-7) plus the
        // email-change form for taking back the account. Single-page recovery
        // is preferred over a deep-link to a one-time revocation token because
        // the email might be opened minutes/hours later when a token would have
        // expired anyway.
        val recoveryUrl = appUrlProperties.clientUrl("/profile/security")

        try {
            lifecycleEmailService.sendNewDeviceLogin(
                to = email,
                locale = user.preferredLanguage.toLocale(),
                deviceLabel = deviceLabel,
                locationLabel = locationLabel,
                signInAt = Instant.now(clock),
                recoveryUrl = recoveryUrl,
            )
            recordOutcome("sent")
        } catch (e: Exception) {
            // SES blip — log + counter, no rethrow (we're @Async, nothing to rethrow to).
            log.warn(
                "NewDeviceLoginNotifier: send FAILED for userId={} (email kept off log per PII discipline). cause={}",
                userId, e.message,
            )
            recordOutcome("send_error")
        }
        // PR-36 §9.3 row 2 — set a transient marker so a subsequent
        // EmailManagementService.requestChange within 10 min can detect
        // the device-change → email-change account-takeover sequence.
        // Done AFTER the email-send branch above so a failed send still
        // marks the device-change event (the signal is independent of
        // whether the user got the alert). Best-effort: Redis exception
        // is swallowed inside `markNewDeviceLogin`.
        suspiciousActivitySignals.markNewDeviceLogin(userId)
    }

    private fun resolveLocationLabel(geonameHeader: Long?, clientIp: String?): String {
        if (geonameHeader != null && geonameHeader > 0L) {
            CityRegistry.findByGeonameId(geonameHeader)?.let { city ->
                return "${city.name} (IP: ${clientIp ?: "—"})"
            }
        }
        return if (!clientIp.isNullOrBlank()) "IP: $clientIp" else "Местоположение неизвестно"
    }

    /**
     * 5-line UA matcher — adequate for the "looks unfamiliar?" security cue.
     * Pulls down to (platform, browser) without a 200 KB UA database. The
     * recipient cross-checks against their own device; we don't need
     * forensic-grade precision (a false "iPhone · Safari" on an iPad is
     * harmless because the user owns both).
     */
    internal fun parseUserAgentLabel(ua: String?): String {
        if (ua.isNullOrBlank()) return "Неизвестное устройство"
        val platform = when {
            ua.contains("iPhone", ignoreCase = true) -> "iPhone"
            ua.contains("iPad", ignoreCase = true) -> "iPad"
            ua.contains("Android", ignoreCase = true) -> "Android"
            ua.contains("Macintosh", ignoreCase = true) || ua.contains("Mac OS X", ignoreCase = true) -> "Mac"
            ua.contains("Windows", ignoreCase = true) -> "Windows"
            ua.contains("Linux", ignoreCase = true) -> "Linux"
            else -> "Устройство"
        }
        val browser = when {
            // Order matters: Edge contains "Chrome" in its UA; Chrome contains "Safari".
            ua.contains("Edg/", ignoreCase = true) -> "Edge"
            ua.contains("Firefox", ignoreCase = true) -> "Firefox"
            ua.contains("Chrome", ignoreCase = true) -> "Chrome"
            ua.contains("Safari", ignoreCase = true) -> "Safari"
            ua.contains("TelegramBot", ignoreCase = true) -> "Telegram"
            else -> "браузер"
        }
        return "$platform · $browser"
    }

    private fun recordOutcome(outcome: String) {
        meterRegistry.counter("auth.new_device_login.notifier", "outcome", outcome).increment()
    }
}
