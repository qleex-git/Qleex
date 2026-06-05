package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.cities.sypexgeo.GeoIpResolver
import com.qleex.common.config.AppUrlProperties
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.security.ClientIpResolver
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Phase 4a — risk-based login detection for staff. After a successful staff login, compares the
 * login geo (SypexGeo/header city id) against the last recorded one and flags:
 *  - **new location** — different city than last time;
 *  - **rapid relocation** — a new city within [StaffAuthProperties.rapidRelocationHours] (a coarse
 *    impossible-travel proxy; precise lat/long isn't exposed by the geo layer).
 * A flag emits an audit (`STAFF_LOGIN_RISK`) + a metric + a security email to the owner (and the
 * configured security inbox). It then records the new geo.
 *
 * **Always fail-open**: gated by [StaffAuthProperties.loginRiskAlertsEnabled] and wrapped so it can
 * never throw into — or delay a failure onto — the login path. The login already happened; this is
 * detection, not a gate.
 */
@Service
class LoginRiskService(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val geoIpResolver: GeoIpResolver,
    private val clientIpResolver: ClientIpResolver,
    private val auditService: AuditService,
    private val lifecycleEmailService: LifecycleEmailService,
    private val appUrlProperties: AppUrlProperties,
    private val staffAuthProperties: StaffAuthProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(LoginRiskService::class.java)

    // Deliberately NOT @Transactional: the login already committed in a prior tx. Each repo call runs
    // in its own (Spring Data) tx, and the whole body is swallowed — so a transient DB error during the
    // best-effort geo write can never surface a commit-time UnexpectedRollbackException onto the login
    // response (which would 500 an already-successful login). This is detection, not a gate.
    fun evaluate(userId: UUID, request: HttpServletRequest) {
        if (!staffAuthProperties.loginRiskAlertsEnabled) return
        runCatching { evaluateInternal(userId, request) }
            .onFailure { log.warn("login-risk evaluation failed (ignored) for userId={}: {}", userId, it.message) }
    }

    private fun evaluateInternal(userId: UUID, request: HttpServletRequest) {
        val user = userRepository.findById(userId).orElse(null) ?: return
        val ip = clientIpResolver.resolve(request)
        val geoname = geonameOf(ip, request)
        val now = Instant.now(clock)
        val prevGeoname = user.lastLoginGeonameId
        val prevAt = user.lastLoginAt

        val newLocation = geoname != null && prevGeoname != null && geoname != prevGeoname
        val rapid = newLocation && prevAt != null &&
            Duration.between(prevAt, now) < Duration.ofHours(staffAuthProperties.rapidRelocationHours)

        if (newLocation) {
            val kind = if (rapid) "rapid_relocation" else "new_location"
            meterRegistry.counter("auth.staff_login_risk", "kind", kind).increment()
            auditService.log(
                action = "STAFF_LOGIN_RISK", actorId = userId, entityType = "AUTH",
                metadata = """{"kind":"$kind","fromGeoname":$prevGeoname,"toGeoname":$geoname}""",
            )
            alert(userId, rapid, now)
        }

        // Always advance the baseline (even when geoname is null we keep the last known one).
        user.lastLoginGeonameId = geoname ?: prevGeoname
        user.lastLoginAt = now
        userRepository.save(user)
    }

    private fun alert(userId: UUID, rapid: Boolean, now: Instant) {
        val user = userRepository.findById(userId).orElse(null) ?: return
        val email = identityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }?.providerUserId
        val incident = if (rapid) {
            "Вход в персонал-аккаунт из новой локации вскоре после предыдущего (возможна компрометация)"
        } else {
            "Вход в персонал-аккаунт из новой локации"
        }
        val severity = if (rapid) "HIGH" else "WARNING"
        val cta = appUrlProperties.adminUrl("/")
        // Owner.
        email?.let {
            runCatching {
                lifecycleEmailService.sendSecurityIncident(it, user.preferredLanguage.toLocale(), incident, severity, now, cta)
            }.onFailure { e -> log.warn("login-risk owner alert failed for userId={}: {}", userId, e.message) }
        }
        // Security inbox copy (e.g. security@qleex.com), when configured — fixed RU locale (the
        // security team's working language, not the staff member's preference).
        staffAuthProperties.securityAlertEmail.takeIf { it.isNotBlank() }?.let { secEmail ->
            runCatching {
                lifecycleEmailService.sendSecurityIncident(
                    secEmail, java.util.Locale.forLanguageTag("ru"),
                    "$incident (userId=$userId)", severity, now, cta,
                )
            }.onFailure { e -> log.warn("login-risk security-inbox alert failed: {}", e.message) }
        }
    }

    private fun geonameOf(ip: String, request: HttpServletRequest): Long? =
        when (val r = geoIpResolver.resolve(ip, request)) {
            is GeoIpResolver.Resolution.FromHeader -> r.geonameId
            is GeoIpResolver.Resolution.FromSypexGeo -> r.geonameId
            is GeoIpResolver.Resolution.Missed -> null
        }
}
