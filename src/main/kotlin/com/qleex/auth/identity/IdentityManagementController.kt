package com.qleex.auth.identity

import com.qleex.auth.ReAuthService
import com.qleex.auth.sender.SmsSender
import com.qleex.bot.BotContext
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.response.ApiResponse
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.Clock

/**
 * Stage 4 connected-accounts REST surface. Gated by
 * `app.identity.management.enabled` — when OFF the bean is absent and every
 * route returns 404 (controller-level @ConditionalOnProperty).
 *
 * Routes:
 * ```
 * GET    /api/v1/app/me/identities                            no step-up
 * POST   /api/v1/app/me/identities/connect-nonce              + step-up
 * POST   /api/v1/app/me/identities/connect/google             + step-up
 * POST   /api/v1/app/me/identities/connect/apple              + step-up
 * POST   /api/v1/app/me/identities/connect/telegram           + step-up
 * DELETE /api/v1/app/me/identities/{provider}                 + step-up
 * ```
 *
 * Step-up enforced at the controller layer BEFORE service call (same pattern
 * as PhoneManagementController). Alert email/SMS dispatched on a virtual
 * thread AFTER the service commits (matches Stage 3 H1 non-blocking refactor).
 */
@RestController
@ConditionalOnProperty(
    prefix = "app.identity.management",
    name = ["enabled"],
    havingValue = "true",
)
class IdentityManagementController(
    private val service: IdentityManagementService,
    private val connectNonceService: ConnectNonceService,
    private val reAuthService: ReAuthService,
    private val lifecycleEmailService: LifecycleEmailService,
    private val smsSender: SmsSender?,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val appUrlProperties: AppUrlProperties,
    private val managementProperties: IdentityManagementProperties,
    @Suppress("unused") private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(IdentityManagementController::class.java)

    // ── list ───────────────────────────────────────────────────────────────────

    @GetMapping("/api/v1/app/me/identities")
    fun list(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<IdentityListResponseDto>> {
        return ResponseEntity.ok(ApiResponse.success(service.listIdentities(user)))
    }

    // ── connect-nonce ──────────────────────────────────────────────────────────

    @PostMapping("/api/v1/app/me/identities/connect-nonce")
    fun connectNonce(
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<ConnectNonceDto>> {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val token = requireBearerToken(request)
        // **Critical (Stage 4 review S-H1)** — use `requireRecentAuth` here,
        // NOT `requireStepUp`. The step-up marker is single-use (GETDEL); if
        // we consume it now, the subsequent `/connect/{provider}` call (which
        // is the actual identity-mutating action) would 401 with
        // MISSING_OTP_MARKER. The step-up marker is reserved for the mutation
        // endpoint; nonce issuance is just a preparatory step that needs
        // recent-auth proof (JWT-iat ≤5min) but doesn't burn the marker.
        reAuthService.requireRecentAuth(token)

        val nonce = connectNonceService.issue(userId)
        return ResponseEntity.ok(
            ApiResponse.success(
                ConnectNonceDto(
                    nonce = nonce,
                    expiresInSeconds = managementProperties.connectNonceTtlSeconds,
                ),
            ),
        )
    }

    // ── connect Google / Apple ─────────────────────────────────────────────────

    @PostMapping("/api/v1/app/me/identities/connect/google")
    fun connectGoogle(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: OAuthConnectDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<IdentitySummaryDto>> {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, userId)

        val summary = service.connectGoogle(user, dto.idToken, dto.nonce)
        dispatchConnectedAlert(user, "Google")
        return ResponseEntity.ok(ApiResponse.success(summary))
    }

    @PostMapping("/api/v1/app/me/identities/connect/apple")
    fun connectApple(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: OAuthConnectDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<IdentitySummaryDto>> {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, userId)

        val summary = service.connectApple(user, dto.idToken, dto.nonce)
        dispatchConnectedAlert(user, "Apple")
        return ResponseEntity.ok(ApiResponse.success(summary))
    }

    // ── connect Telegram ───────────────────────────────────────────────────────

    @PostMapping("/api/v1/app/me/identities/connect/telegram")
    fun connectTelegram(
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<TelegramConnectIntentDto>> {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, userId)

        // Use the user's account context to pick the right bot (CLIENT vs MASTER).
        // The actual identity creation happens out-of-band when the user taps
        // Start in TG; that path fires the alert separately via the bot handler.
        // We do NOT dispatch the alert here — the identity isn't created yet.
        val botContext = if (user.accountContext == com.qleex.auth.AccountContext.MASTER) BotContext.MASTER else BotContext.CLIENT
        val intent = service.requestTelegramLink(user, botContext)
        return ResponseEntity.ok(ApiResponse.success(intent))
    }

    // ── disconnect ─────────────────────────────────────────────────────────────

    @DeleteMapping("/api/v1/app/me/identities/{provider}")
    fun disconnect(
        @AuthenticationPrincipal user: User,
        @PathVariable provider: String,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, userId)

        val parsedProvider = try {
            AuthProvider.valueOf(provider.uppercase())
        } catch (e: IllegalArgumentException) {
            throw com.qleex.common.exception.BusinessRuleException(
                "Unknown provider",
                com.qleex.common.response.ErrorCode.IDENTITY_NOT_FOUND,
            )
        }

        service.disconnect(user, parsedProvider)
        // Stage 4 review S-H2 — disconnect fires a security alert too.
        // Removing a login vector narrows recovery options; legitimate-owner
        // must be notified so they can spot an attacker rapidly removing
        // their channels.
        dispatchIdentityAlert(user, providerLabel(parsedProvider), event = AlertEvent.DISCONNECTED)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    // ── alert dispatch (async via virtual thread, Stage-3 H1 pattern) ──────────

    private enum class AlertEvent { CONNECTED, DISCONNECTED }

    private fun dispatchConnectedAlert(user: User, providerLabel: String) =
        dispatchIdentityAlert(user, providerLabel, AlertEvent.CONNECTED)

    private fun dispatchIdentityAlert(user: User, providerLabel: String, event: AlertEvent) {
        val userId = user.id ?: return
        // Snapshot identities at controller time so the virtual thread doesn't
        // depend on persistence context (would error on lazy-load after the
        // request's @Transactional scope closes).
        val identities = userAuthIdentityRepository.findAllByUserId(userId)
        val verifiedEmail = identities.firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }?.providerUserId
        val verifiedPhone = identities.firstOrNull { it.provider == AuthProvider.PHONE && it.verified }?.providerUserId
        val locale = user.preferredLanguage.toLocale()
        val now = java.time.Instant.now(clock)
        val recoveryUrl = appUrlProperties.clientUrl("/profile/security")
        val isRu = locale.language == "ru"
        val smsBody = when (event) {
            AlertEvent.CONNECTED ->
                if (isRu) "Qleex: к аккаунту привязан $providerLabel. Не вы? $recoveryUrl"
                else "Qleex: $providerLabel connected to your account. Not you? $recoveryUrl"
            AlertEvent.DISCONNECTED ->
                if (isRu) "Qleex: отключён способ входа $providerLabel. Не вы? $recoveryUrl"
                else "Qleex: $providerLabel disconnected from your account. Not you? $recoveryUrl"
        }

        Thread.startVirtualThread {
            var sent = false
            if (verifiedEmail != null) {
                try {
                    when (event) {
                        AlertEvent.CONNECTED -> lifecycleEmailService.sendIdentityConnected(
                            to = verifiedEmail, locale = locale, providerLabel = providerLabel,
                            connectedAt = now, recoveryUrl = recoveryUrl,
                        )
                        AlertEvent.DISCONNECTED -> lifecycleEmailService.sendIdentityDisconnected(
                            to = verifiedEmail, locale = locale, providerLabel = providerLabel,
                            disconnectedAt = now, recoveryUrl = recoveryUrl,
                        )
                    }
                    sent = true
                } catch (e: Exception) {
                    log.warn("identity-${event.name} email failed for userId={}: {}", userId, e.message)
                }
            }
            if (!sent && verifiedPhone != null && smsSender != null) {
                try {
                    smsSender.sendSms(verifiedPhone, smsBody)
                    sent = true
                } catch (e: Exception) {
                    log.warn("identity-${event.name} SMS failed for userId={}: {}", userId, e.message)
                }
            }
            if (!sent) {
                log.warn("identity.alert.no_channel — userId={} has no verified email/phone to receive {} alert", userId, event.name)
            }
        }
    }

    private fun providerLabel(p: AuthProvider): String = when (p) {
        AuthProvider.GOOGLE -> "Google"
        AuthProvider.APPLE -> "Apple"
        AuthProvider.TELEGRAM -> "Telegram"
        AuthProvider.EMAIL -> "Email"
        AuthProvider.PHONE -> "Phone"
    }

    // ── auth helpers ───────────────────────────────────────────────────────────

    private fun requireBearerToken(request: HttpServletRequest): String {
        val header = request.getHeader("Authorization")
            ?: throw BadCredentialsException("Authorization header missing")
        val token = header.removePrefix("Bearer ").trim()
        if (token.isBlank()) throw BadCredentialsException("Bearer token missing")
        return token
    }
}
