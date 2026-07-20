package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.EmailOtpRequestDto
import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.OAuthLoginDto
import com.qleex.auth.dto.PhoneOtpRequestDto
import com.qleex.auth.dto.PhoneOtpResponseDto
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.dto.StaffLoginDto
import com.qleex.auth.dto.StaffLoginStep1ResponseDto
import com.qleex.auth.dto.StaffLoginVerifyDto
import com.qleex.auth.dto.StaffLoginVerifyResponseDto
import com.qleex.auth.dto.TelegramAuthDto
import com.qleex.auth.dto.TelegramLoginIntentResponseDto
import com.qleex.auth.dto.TelegramLoginVerifyDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.oauth.AppleOAuthService
import com.qleex.auth.oauth.GoogleOAuthService
import com.qleex.auth.sender.DeliveryChannel
import com.qleex.auth.telegram.TelegramLoginService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.security.CaptchaService
import com.qleex.security.TurnstileActions
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.ObjectMapper
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

@RestController
@RequestMapping("/api/v1/auth")
class AuthController(
    private val authService: AuthService,
    private val staffPasswordService: com.qleex.auth.staff.StaffPasswordService,
    private val telegramAuthService: TelegramAuthService,
    private val googleOAuthService: GoogleOAuthService,
    private val appleOAuthService: AppleOAuthService,
    private val captchaService: CaptchaService,
    private val clientIpResolver: com.qleex.security.ClientIpResolver,
    private val phoneAuthFlag: PhoneAuthFeatureFlag,
    private val magicLinkFlag: com.qleex.auth.magiclink.MagicLinkFeatureFlag,
    private val auditService: AuditService,
    private val meterRegistry: MeterRegistry,
    private val objectMapper: ObjectMapper,
    private val loginRiskService: LoginRiskService,
    // Default instance makes @WebMvcTest(AuthController) slices (which don't scan
    // @Component beans) construct without an explicit bean; the full app context
    // injects the singleton. RequestSurfaceResolver is stateless, so both are equivalent.
    private val requestSurfaceResolver: RequestSurfaceResolver = RequestSurfaceResolver(),
    @Value("\${app.auth.otp.pepper:}") private val otpPepper: String,
) {
    private val log = LoggerFactory.getLogger(AuthController::class.java)

    @Autowired(required = false)
    private val telegramLoginService: TelegramLoginService? = null

    @PostMapping("/phone/request")
    fun requestPhoneOtp(
        @Valid @RequestBody dto: PhoneOtpRequestDto,
        @RequestHeader("X-Turnstile-Token", required = false) turnstileToken: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PhoneOtpResponseDto>> {
        val host = request.getHeader("Host")
        if (!phoneAuthFlag.isEnabled || phoneAuthFlag.isStaffSubdomain(host)) {
            recordPhoneAuthDisabledHit("request", request)
            phoneAuthFlag.require(host)
        }
        if (!captchaService.verify(turnstileToken, clientIpResolver.resolve(request), TurnstileActions.PHONE_OTP_REQUEST)) {
            throw BusinessRuleException("Проверка CAPTCHA не пройдена")
        }
        val response = authService.requestPhoneOtp(dto.phone, dto.channel ?: DeliveryChannel.TELEGRAM)
        return ResponseEntity.ok(ApiResponse.success(response, "OTP sent"))
    }

    @PostMapping("/phone/verify")
    fun verifyPhoneOtp(
        @Valid @RequestBody dto: PhoneOtpVerifyDto,
        @RequestHeader("X-Registration-Context", required = false) contextHeader: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.auth.dto.AuthVerifyResponseDto>> {
        val host = request.getHeader("Host")
        if (!phoneAuthFlag.isEnabled || phoneAuthFlag.isStaffSubdomain(host)) {
            recordPhoneAuthDisabledHit("verify", request)
            phoneAuthFlag.require(host)
        }
        val context = resolveContext(contextHeader, request)
        val tokens = authService.verifyPhoneOtp(dto, context, buildLegalContext(dto.registrationData, request))
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }

    /**
     * Records a hit on a disabled phone-auth endpoint for observability — counter
     * for live alerting, audit row for forensic retention. Hashes IP + User-Agent
     * via HMAC-SHA-256 keyed by `app.auth.otp.pepper` so we never log raw PII on
     * a path that returns 404 (defensive-in-depth for stale clients / scanners).
     *
     * Always followed by `phoneAuthFlag.require()` at the call site; this helper
     * does NOT throw so audit/metric ordering is explicit at the caller.
     */
    private fun recordPhoneAuthDisabledHit(endpoint: String, request: HttpServletRequest) {
        meterRegistry.counter("auth.phone.disabled_hits", "endpoint", endpoint).increment()
        val ip = clientIpResolver.resolve(request)
        val ua = request.getHeader("User-Agent")
        val metadata = objectMapper.writeValueAsString(
            mapOf(
                "endpoint" to endpoint,
                "ipHash" to hashForAudit(ip),
                "uaHash" to hashForAudit(ua),
            ),
        )
        auditService.log(
            action = "PHONE_AUTH_DISABLED_HIT",
            entityType = "AUTH",
            metadata = metadata,
        )
    }

    private fun hashForAudit(value: String?): String? {
        if (value.isNullOrBlank()) return null
        // Returning null when the pepper is unconfigured is intentional. The
        // earlier hardcoded fallback key (`"qleex-audit-hasher-fallback"`)
        // produced a deterministic HMAC anyone reading the source could
        // recompute — defeating the pseudonymisation that justifies storing
        // IP / UA hashes at all. On prod / staging the pepper IS configured
        // (validated by OtpCodeService bean wiring), so the audit row still
        // gets the forensic value. On dev / test profiles the row simply
        // omits ipHash / uaHash — no fake pseudonym.
        if (otpPepper.isBlank()) return null
        val keyBytes = otpPepper.toByteArray(StandardCharsets.UTF_8)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(keyBytes, "HmacSHA256")) }
        val digest = mac.doFinal(value.toByteArray(StandardCharsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest).take(16)
    }

    @PostMapping("/email/request")
    fun requestEmailOtp(
        @Valid @RequestBody dto: EmailOtpRequestDto,
        @RequestHeader("X-Turnstile-Token", required = false) turnstileToken: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        if (!captchaService.verify(turnstileToken, clientIpResolver.resolve(request), TurnstileActions.EMAIL_OTP_REQUEST)) {
            throw BusinessRuleException("Проверка CAPTCHA не пройдена")
        }
        // Brand the OTP email per origin sub-site: master.qleex.com → otp-login-master.
        val master = resolveContext(null, request) == AccountContext.MASTER
        authService.requestEmailOtp(dto.email, master = master)
        return ResponseEntity.ok(ApiResponse.success(Unit, "OTP sent"))
    }

    @PostMapping("/email/verify")
    fun verifyEmailOtp(
        @Valid @RequestBody dto: EmailOtpVerifyDto,
        @RequestHeader("X-Registration-Context", required = false) contextHeader: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.auth.dto.AuthVerifyResponseDto>> {
        val context = resolveContext(contextHeader, request)
        val tokens = authService.verifyEmailOtp(dto, context, buildLegalContext(dto.registrationData, request))
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }

    @PostMapping("/email/magic-link/request")
    fun requestMagicLink(
        @Valid @RequestBody dto: com.qleex.auth.dto.MagicLinkRequestDto,
        @RequestHeader("X-Turnstile-Token", required = false) turnstileToken: String?,
        @RequestHeader("X-Registration-Context", required = false) contextHeader: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<Unit>> {
        // 404 if disabled OR an admin/support sub-site (magic-link is CLIENT/MASTER only).
        magicLinkFlag.require(request.getHeader("Host"))
        if (!captchaService.verify(turnstileToken, clientIpResolver.resolve(request), TurnstileActions.MAGIC_LINK_REQUEST)) {
            throw BusinessRuleException("Проверка CAPTCHA не пройдена")
        }
        val context = resolveContext(contextHeader, request)
        authService.requestMagicLink(
            email = dto.email,
            context = context,
            requestIpPrefix = com.qleex.users.IpPrefix.compute(clientIpResolver.resolve(request)),
            userAgent = request.getHeader("User-Agent"),
            locale = java.util.Locale.forLanguageTag(resolveAcceptLanguage(request)),
        )
        // Always 200 — unified sign-in/sign-up, no account-existence enumeration.
        return ResponseEntity.ok(ApiResponse.success(Unit, "Magic link sent"))
    }

    @PostMapping("/email/magic-link/verify")
    fun verifyMagicLink(
        @Valid @RequestBody dto: com.qleex.auth.dto.MagicLinkVerifyDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.auth.dto.AuthVerifyResponseDto>> {
        magicLinkFlag.require(request.getHeader("Host"))
        val response = authService.verifyMagicLink(
            rawToken = dto.token,
            deviceId = dto.deviceId,
            requestIpPrefix = com.qleex.users.IpPrefix.compute(clientIpResolver.resolve(request)),
            userAgent = request.getHeader("User-Agent"),
            legalContext = buildLegalContext(dto.registrationData, request),
        )
        return ResponseEntity.ok(ApiResponse.success(response))
    }

    /**
     * Stage 2 of the two-stage registration flow — completes a pending
     * registration issued by a prior `/auth/{provider}/verify` call.
     *
     * Body carries the legal-acceptance bundle (TERMS / PRIVACY / PD_CONSENT
     * / AGE_DECLARATION) collected on the consent screen plus an optional
     * marketing opt-in. All of it lands in one database transaction with
     * user creation — no drift between auth state and consent state.
     *
     * Default + only signup path since 2026-05-23. Cached legacy clients
     * that still bundle `registrationData` on verify use the strict path
     * inside `findOrCreateUserWithLegalGate` and never reach this endpoint —
     * which is the intended backwards-compat fallthrough.
     */
    @PostMapping("/registration/complete")
    fun completeRegistration(
        @Valid @RequestBody dto: com.qleex.auth.dto.RegistrationCompleteDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.auth.dto.AuthVerifyResponseDto>> {
        val ip = clientIpResolver.resolve(request)
        val ua = request.getHeader("User-Agent")
        // Pass `request` through so `LegalRegistrationContext` carries it into
        // `LegalDocumentService.recordAcceptanceForDocs` — needed to populate
        // IP + UA on the `user_legal_acceptances` audit row (152-ФЗ ст.9
        // evidentiary record).
        val response = authService.completePendingRegistration(dto, ip, ua, request)
        return ResponseEntity.ok(ApiResponse.success(response))
    }

    @PostMapping("/telegram")
    fun telegramAuth(
        @Valid @RequestBody dto: TelegramAuthDto,
        @RequestHeader("X-Registration-Context", required = false) contextHeader: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.auth.dto.AuthVerifyResponseDto>> {
        if (!contextHeader.isNullOrBlank()) {
            log.debug("X-Registration-Context={} ignored for Mini App auth — context determined by signature", contextHeader)
        }
        val tokens = telegramAuthService.authenticate(dto, buildLegalContext(dto.registrationData, request))
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }

    @PostMapping("/telegram/intent")
    fun telegramLoginIntent(
        @RequestHeader("X-Registration-Context", required = false) contextHeader: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<TelegramLoginIntentResponseDto>> {
        val service = telegramLoginService
            ?: throw NotFoundException("Вход через Telegram недоступен")
        val context = resolveContext(contextHeader, request)
        val intent = service.createIntent(context)
        return ResponseEntity.ok(ApiResponse.success(intent))
    }

    @PostMapping("/telegram/verify")
    fun telegramLoginVerify(
        @Valid @RequestBody dto: TelegramLoginVerifyDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.auth.dto.AuthVerifyResponseDto>> {
        val service = telegramLoginService
            ?: throw NotFoundException("Вход через Telegram недоступен")
        // CLIENT-only in A0: verify reads context from session in A1
        val tokens = service.verify(dto, buildLegalContext(dto.registrationData, request))
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }

    @PostMapping("/google")
    fun googleAuth(
        @Valid @RequestBody dto: OAuthLoginDto,
        @RequestHeader("X-Registration-Context", required = false) contextHeader: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.auth.dto.AuthVerifyResponseDto>> {
        val context = resolveContext(contextHeader, request)
        val tokens = googleOAuthService.authenticate(dto, context, buildLegalContext(dto.registrationData, request))
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }

    @PostMapping("/apple")
    fun appleAuth(
        @Valid @RequestBody dto: OAuthLoginDto,
        @RequestHeader("X-Registration-Context", required = false) contextHeader: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<com.qleex.auth.dto.AuthVerifyResponseDto>> {
        val context = resolveContext(contextHeader, request)
        val tokens = appleOAuthService.authenticate(dto, context, buildLegalContext(dto.registrationData, request))
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }

    /**
     * Builds a `LegalRegistrationContext` for the auth-service first-time-create
     * gate. Returns null when the frontend supplied no `registrationData`
     * (returning user); otherwise wraps acceptances + demographics + the
     * inbound request (for IP / UA capture in the audit row).
     *
     * Validation of the bundle's contents (mandatory acceptance set, 18+
     * declaration, birthDate sanity) is the responsibility of
     * `LegalGateService`. This helper just maps the DTO shape.
     */
    private fun buildLegalContext(
        reg: com.qleex.auth.dto.RegistrationDataDto?,
        request: HttpServletRequest,
    ): com.qleex.legal.LegalRegistrationContext? {
        val r = reg ?: return null
        return com.qleex.legal.LegalRegistrationContext(
            acceptedDocumentIds = r.acceptances.orEmpty(),
            ageDeclared = r.ageDeclared ?: false,
            gender = r.gender,
            birthDate = r.birthDate,
            request = request,
            locale = resolveAcceptLanguage(request),
        )
    }

    /**
     * Resolve the document locale from `Accept-Language`. Returns `"en"` when
     * the highest-q tag starts with `en`, else `"ru"` (the LegalDocument seed
     * default). Previously the locale was hardcoded to `"ru"` here, which made
     * `LegalGateService.findCurrent(type, "ru")` resolve a different document
     * version than what the user actually saw if their session was English.
     * No security impact (the document ID is validated by UUID, not locale)
     * but a UX consistency gap caught by the 2026-05-24 audit.
     */
    private fun resolveAcceptLanguage(request: HttpServletRequest): String {
        val header = request.getHeader("Accept-Language")?.trim().orEmpty()
        if (header.isEmpty()) return "ru"
        // Best-effort parse: take the first tag, strip quality+region. Avoids
        // pulling in a full RFC 4647 lookup just for a 2-locale split.
        val firstTag = header.substringBefore(',').substringBefore(';').trim().lowercase()
        return if (firstTag.startsWith("en")) "en" else "ru"
    }

    @PostMapping("/refresh")
    fun refresh(
        @Valid @RequestBody dto: RefreshRequestDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<TokenResponseDto>> {
        // Surface is carried by the BFF-forwarded X-Qleex-Surface header (this
        // server-to-server hop has no Origin) so the rotation can reject a refresh
        // whose RT was minted for a different surface. See AuthSurface.
        val tokens = authService.refresh(dto, requestSurfaceResolver.resolveOrNull(request))
        return ResponseEntity.ok(ApiResponse.success(tokens))
    }

    /**
     * Revoke the session behind the presented refresh token — the server side of
     * logout, which until now did not exist: the BFF only dropped the cookie, so
     * the row stayed refreshable for its full 30 days and every login left another
     * "active session" behind.
     *
     * The RT itself is the credential (a signed-out client has no access token to
     * present), and the response is a constant 200 whether or not the token
     * matched — this endpoint must never become an oracle for which RTs are live.
     */
    @PostMapping("/logout")
    fun logout(@Valid @RequestBody dto: RefreshRequestDto): ResponseEntity<ApiResponse<Nothing?>> {
        authService.logout(dto.refreshToken)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    /**
     * Staff login STEP 1 — email + password. On success sends the email-OTP and returns a
     * pre-auth token (step 2 verifies the OTP). Break-glass (`app.auth.staff.otp-required=false`)
     * returns tokens directly.
     */
    @PostMapping("/staff/login")
    fun staffLogin(
        @Valid @RequestBody dto: StaffLoginDto,
        @RequestHeader("X-Turnstile-Token", required = false) turnstileToken: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<StaffLoginStep1ResponseDto>> {
        if (!captchaService.verify(turnstileToken, clientIpResolver.resolve(request), TurnstileActions.STAFF_LOGIN)) {
            throw com.qleex.common.exception.BusinessRuleException("Проверка CAPTCHA не пройдена")
        }
        val audience = StaffAudience.resolve(request.getHeader("Host"), request.getHeader("Origin"))
        val r = authService.staffLoginStep1(dto.email, dto.password, dto.deviceId, audience)
        val body = if (r.otpRequired) {
            StaffLoginStep1ResponseDto(otpRequired = true, preAuthToken = r.preAuthToken, mfaMethod = r.mfaMethod)
        } else {
            // Break-glass (OTP off) — the weakest mode, so risk-evaluate it too (Phase 4a, fail-open).
            r.userId?.let { loginRiskService.evaluate(it, request) }
            StaffLoginStep1ResponseDto(
                otpRequired = false,
                accessToken = r.tokens!!.accessToken,
                refreshToken = r.tokens.refreshToken,
                tokenType = r.tokens.tokenType,
                mustChangePassword = r.mustChangePassword,
            )
        }
        return ResponseEntity.ok(ApiResponse.success(body))
    }

    /** Staff login STEP 2 — verify the email-OTP against the step-1 pre-auth token.
     *
     * NO captcha gate here, by design. Captcha is an anti-automation control for the
     * UNAUTHENTICATED entry point — that's step 1 (`/staff/login`), which keeps it. Step 2 is
     * reachable only with a valid step-1 pre-auth token (HMAC-signed proof that captcha + password
     * already passed) and is further bounded by the OTP's own per-code attempt cap + expiry + send
     * rate-limit. A second captcha adds no security but DOES break the flow: captcha tokens
     * (Yandex SmartCaptcha / Turnstile) are single-use, so the step-1 token is already spent and the
     * OTP screen has no widget to mint a fresh one — every verify failed `CAPTCHA не пройдена`
     * BEFORE the OTP was ever checked, which users saw as "код неверный". The WebAuthn + recovery
     * step-2 endpoints already (correctly) trust the pre-auth token with no captcha; this aligns
     * email-OTP with them. The `X-Turnstile-Token` header stays accepted-but-ignored for back-compat.
     */
    @PostMapping("/staff/login/verify")
    fun staffLoginVerify(
        @Valid @RequestBody dto: StaffLoginVerifyDto,
        @RequestHeader("X-Turnstile-Token", required = false) turnstileToken: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<StaffLoginVerifyResponseDto>> {
        val r = authService.staffLoginVerify(dto.preAuthToken, dto.code, dto.deviceId)
        loginRiskService.evaluate(r.userId, request) // Phase 4a — fail-open detection, never blocks
        return ResponseEntity.ok(ApiResponse.success(r.toResponseDto()))
    }

    /** Staff login STEP 2 (WebAuthn) — options: assertion challenge bound to the pre-auth token. */
    @PostMapping("/staff/login/webauthn/options")
    fun staffLoginWebauthnOptions(
        @Valid @RequestBody dto: com.qleex.auth.dto.StaffWebauthnLoginDto,
    ): ResponseEntity<ApiResponse<String>> =
        ResponseEntity.ok(ApiResponse.success(authService.staffLoginWebauthnOptions(dto.preAuthToken)))

    /** Staff login STEP 2 (WebAuthn) — verify the passkey assertion → tokens. */
    @PostMapping("/staff/login/webauthn/verify")
    fun staffLoginWebauthnVerify(
        @Valid @RequestBody dto: com.qleex.auth.dto.StaffWebauthnLoginDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<StaffLoginVerifyResponseDto>> {
        val assertion = dto.assertion ?: throw com.qleex.common.exception.BusinessRuleException("assertion required")
        val r = authService.staffLoginWebauthnVerify(dto.preAuthToken, assertion, dto.deviceId)
        loginRiskService.evaluate(r.userId, request)
        return ResponseEntity.ok(ApiResponse.success(r.toResponseDto()))
    }

    /** Staff login STEP 2 (recovery code) — single-use; forces re-enrollment. */
    @PostMapping("/staff/login/recovery")
    fun staffLoginRecovery(
        @Valid @RequestBody dto: com.qleex.auth.dto.StaffRecoveryLoginDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<StaffLoginVerifyResponseDto>> {
        val r = authService.staffLoginRecovery(dto.preAuthToken, dto.recoveryCode, dto.deviceId)
        loginRiskService.evaluate(r.userId, request)
        return ResponseEntity.ok(ApiResponse.success(r.toResponseDto()))
    }

    private fun StaffLoginVerifyResult.toResponseDto() = StaffLoginVerifyResponseDto(
        accessToken = tokens.accessToken,
        refreshToken = tokens.refreshToken,
        tokenType = tokens.tokenType,
        mustChangePassword = mustChangePassword,
    )

    /** Self-service password change for a logged-in staff member (clears must-change-password). */
    @PostMapping("/staff/password/change")
    fun staffChangePassword(
        @Valid @RequestBody dto: com.qleex.auth.dto.StaffChangePasswordDto,
        @org.springframework.security.core.annotation.AuthenticationPrincipal user: com.qleex.users.entity.User?,
    ): ResponseEntity<ApiResponse<Unit>> {
        val u = user ?: throw com.qleex.common.exception.BusinessRuleException("Требуется авторизация")
        staffPasswordService.changeOwnPassword(u.id!!, dto.currentPassword, dto.newPassword)
        return ResponseEntity.ok(ApiResponse.success(Unit, "Пароль изменён"))
    }

    // Cleanup 2026-06: legacy /staff/email/{request,verify} endpoints removed.
    // Staff sign-in is now exclusively the chained /staff/login → /staff/login/verify
    // flow above (email+password → email-OTP).

    private fun resolveContext(contextHeader: String?, request: HttpServletRequest): AccountContext {
        // X-Registration-Context header is ignored — context derived from trusted Host/Origin only
        val host = request.getHeader("Host")
        val origin = request.getHeader("Origin")
        return AccountContext.resolve(contextHeader, host, origin)
    }
}
