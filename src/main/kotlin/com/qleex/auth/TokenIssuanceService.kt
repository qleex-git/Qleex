package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.consent.ConsentService
import com.qleex.security.JwtService
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.UserStatus
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper

/**
 * Phase C1.4 — extracted from AuthService.
 *
 * Owns the access + refresh token issuance for any successful sign-in
 * path. Encapsulates two policies:
 *  - **Staff provider gating** — if the user is a staff role, only
 *    providers in [STAFF_ALLOWED_PROVIDERS] may mint tokens; any
 *    [STAFF_BLOCKED_PROVIDERS] attempt is audited + metered and
 *    rejected with a generic BadCredentialsException (enumeration
 *    resistance). Stage 4 extended this from {PHONE} to {PHONE,
 *    GOOGLE, APPLE, TELEGRAM} so attaching a Google identity to a
 *    staff account can't convert that account into a Google-loginable
 *    bypass of staff-OTP-only.
 *  - **Token rotation primitives** — generateRawToken + saveRefreshToken
 *    via RefreshTokenIssuer; consent merge-on-login if a device is
 *    bound.
 *
 * Extracted independently of StaffAuthService / UserCreationService so
 * those future cuts depend on this service (no circular dep back to
 * AuthService).
 */
@Service
class TokenIssuanceService(
    private val issuer: RefreshTokenIssuer,
    private val jwtService: JwtService,
    private val consentService: ConsentService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
) {

    companion object {
        /**
         * Providers whose authentication must NEVER mint tokens for staff
         * roles. Staff sign in via the staff-only email-OTP / email+password
         * flow on admin.* / support.* sub-sites; every other provider is
         * client/master-only.
         */
        val STAFF_BLOCKED_PROVIDERS = setOf(
            AuthProvider.PHONE,
            AuthProvider.GOOGLE,
            AuthProvider.APPLE,
            AuthProvider.TELEGRAM,
            // EMAIL is blocked too: staff sign in ONLY via the dedicated
            // password→email-OTP flow (StaffAuthService), which passes
            // allowStaffEmail=true. Every other EMAIL path — the client
            // email-OTP verify + magic-link — therefore mints NO tokens for a
            // staff role (closes the client-email staff bypass).
            AuthProvider.EMAIL,
        )

        /**
         * Providers that staff ARE allowed to use for sign-in WITHOUT the
         * dedicated-flow bypass. Empty: staff have no general-purpose provider
         * — the only staff sign-in is the password→email-OTP flow. The two sets
         * MUST cover every [AuthProvider]; the init-block assertion below
         * fails-fast at startup if a future enum addition isn't classified.
         */
        val STAFF_ALLOWED_PROVIDERS = emptySet<AuthProvider>()

        /**
         * Statuses that must never be issued tokens. PENDING_DELETION is
         * deliberately ABSENT — it's a grace-window state that can still sign in
         * (consistent with JwtAuthFilter). This set is the single authoritative
         * gate at the issuance chokepoint; the inline checks at the individual
         * sign-in paths (AuthService / TelegramLoginService / OAuth) remain as
         * fast-fail, but this backstop closes the drift hazard if one is missed.
         */
        val BLOCKED_STATUSES = setOf(UserStatus.SUSPENDED, UserStatus.BANNED, UserStatus.DELETED)
    }

    init {
        // Exhaustive classification check — a new AuthProvider added without
        // being explicitly assigned to either STAFF_BLOCKED_PROVIDERS or
        // STAFF_ALLOWED_PROVIDERS would otherwise default to "allowed"
        // (since generateTokens only checks BLOCKED). This makes the
        // boundary defaults-secure: future additions must pick a side
        // before the app boots.
        val classified = STAFF_BLOCKED_PROVIDERS + STAFF_ALLOWED_PROVIDERS
        val unclassified = AuthProvider.values().toSet() - classified
        check(unclassified.isEmpty()) {
            "AuthProvider values must be classified in STAFF_BLOCKED_PROVIDERS or " +
                "STAFF_ALLOWED_PROVIDERS — unclassified: $unclassified"
        }
    }

    // Persists a refresh token (issuer.saveRefreshToken) + optional consent merge,
    // so it MUST run in a transaction. All current callers are @Transactional, but
    // make the requirement explicit so a future non-transactional caller can't let
    // the RT save auto-commit detached from the parent operation.
    @Transactional(propagation = Propagation.REQUIRED)
    fun generateTokens(
        user: User,
        deviceId: String?,
        provider: AuthProvider,
        isNewUser: Boolean = false,
        // Set ONLY by the dedicated staff password→email-OTP flow
        // (StaffAuthService). Lets that flow mint EMAIL tokens for staff even
        // though EMAIL is in STAFF_BLOCKED_PROVIDERS — no other caller passes it,
        // so client EMAIL paths still reject staff.
        allowStaffEmail: Boolean = false,
    ): TokenResponseDto {
        val staffEmailBypass = provider == AuthProvider.EMAIL && allowStaffEmail
        if (user.role.isStaff && provider in STAFF_BLOCKED_PROVIDERS && !staffEmailBypass) {
            // PHONE keeps its dedicated action name + counter so existing
            // SIEM rules + Grafana panels keyed on `STAFF_PHONE_LOGIN_BLOCKED`
            // / `auth.phone.staff_blocked` continue to fire. EMAIL gets its own
            // action (client-email staff bypass attempt); OAuth+Telegram share
            // the unified action; metadata carries the specific provider.
            val auditAction = when (provider) {
                AuthProvider.PHONE -> "STAFF_PHONE_LOGIN_BLOCKED"
                AuthProvider.EMAIL -> "STAFF_EMAIL_LOGIN_BLOCKED"
                else -> "STAFF_OAUTH_LOGIN_BLOCKED"
            }
            auditService.log(
                action = auditAction,
                actorId = user.id,
                entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(
                    mapOf("role" to user.role.name, "provider" to provider.name),
                ),
            )
            meterRegistry.counter(
                "auth.oauth.staff_blocked",
                "role", user.role.name,
                "provider", provider.name,
            ).increment()
            if (provider == AuthProvider.PHONE) {
                meterRegistry.counter("auth.phone.staff_blocked", "role", user.role.name).increment()
            }
            throw BadCredentialsException("Authentication failed")
        }

        // Defence-in-depth backstop: never mint tokens for a blocked account, even if
        // a sign-in path forgot its inline status check (drift hazard — the gate was
        // duplicated across 4+ callers). PENDING_DELETION is intentionally allowed.
        if (user.status in BLOCKED_STATUSES) {
            throw BadCredentialsException("Authentication failed")
        }

        // T1.1 — a STUB (master-created off-platform contact) has no auth identity by construction,
        // and a merged-away tombstone's data lives on the survivor. Neither has a legitimate login;
        // refuse tokens at the authoritative chokepoint even if a future path reaches here.
        if (user.contactKind == ContactKind.STUB || user.mergedIntoUserId != null) {
            throw BadCredentialsException("Authentication failed")
        }

        val rawRefreshToken = issuer.generateRawToken()
        val savedRt = issuer.saveRefreshToken(user, rawRefreshToken, deviceId)
        val userId = user.id
        if (deviceId != null && userId != null) {
            consentService.mergeOnLogin(deviceId, userId)
        }
        return TokenResponseDto(
            // Bind the AT to the same surface the RT was minted for (resolved from
            // the login request inside saveRefreshToken) — see AuthSurface.
            accessToken = jwtService.generateAccessToken(
                user, savedRt.sessionId, AuthSurface.fromName(savedRt.surface),
            ),
            refreshToken = rawRefreshToken,
            isNewUser = isNewUser,
        )
    }
}
