package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.dto.AuthVerifyResponseDto
import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.PhoneOtpResponseDto
import com.qleex.auth.dto.PhoneOtpVerifyDto
import com.qleex.auth.dto.RefreshRequestDto
import com.qleex.auth.dto.RegistrationCompleteDto
import com.qleex.auth.dto.TokenResponseDto
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.registration.RegistrationOutcome
import com.qleex.auth.registration.RegistrationPendingTokenService
import com.qleex.auth.registration.RegistrationService
import com.qleex.auth.sender.DeliveryChannel
import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.PhoneCodeDeliveryService
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.cities.sypexgeo.GeoIpResolver
import com.qleex.common.config.AppUrlProperties
import com.qleex.consent.ConsentService
import com.qleex.legal.LegalDocumentService
import com.qleex.legal.LegalGateService
import com.qleex.legal.LegalRegistrationContext
import com.qleex.legal.repository.LegalDocumentRepository
import com.qleex.notifications.email.NewDeviceLoginEvent
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.notifications.transport.OtpEmailService
import com.qleex.security.ClientIpResolver
import com.qleex.security.JwtService
import com.qleex.users.entity.RefreshToken
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class AuthService(
    private val consentService: ConsentService,
    private val otpCodeService: OtpCodeService,
    private val phoneCodeDeliveryService: PhoneCodeDeliveryService,
    private val otpEmailService: OtpEmailService,
    private val lifecycleEmailService: LifecycleEmailService,
    private val auditService: AuditService,
    private val jwtService: JwtService,
    private val objectMapper: ObjectMapper,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val refreshTokenRepository: RefreshTokenRepository,
    private val refreshTokenReuseService: RefreshTokenReuseService,
    private val accessTokenBlocklistService: AccessTokenBlocklistService,
    private val passwordEncoder: PasswordEncoder,
    private val staffAuthProperties: StaffAuthProperties,
    private val appUrlProperties: AppUrlProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    private val legalGateService: LegalGateService,
    private val legalDocumentService: LegalDocumentService,
    private val legalDocumentRepository: LegalDocumentRepository,
    @Value("\${app.jwt.refresh-token-expiration}") private val refreshTokenExpiration: Long,
    @Value("\${app.auth.otp.cooldown-seconds:60}") private val otpCooldownSeconds: Int = 60,
    @Value("\${app.auth.otp.ttl-seconds}") private val otpTtlSeconds: Int = 300,
    // Defaulted-last so existing positional test fixtures stay compatible. PR-10.
    // Direct injection over @Service-bean-via-autowire because we need them at
    // exactly one call site (notifyNewDeviceLoginIfApplicable) and explicit deps
    // are easier to mock + swap than a hidden context lookup.
    private val applicationEventPublisher: ApplicationEventPublisher? = null,
    private val clientIpResolver: ClientIpResolver? = null,
    // V68 — populate session metadata (UA + IP-prefix) immediately after RT
    // insert so /me/sessions can render a useful list even before the first
    // refresh-rotation. Nullable + defaulted to keep positional test
    // fixtures compiling.
    private val sessionMetadataService: com.qleex.users.SessionMetadataService? = null,
    // Two-stage registration dep — defaulted so existing positional test
    // fixtures continue to compile without modification. Production wiring
    // is via Spring DI; tests that exercise the new flow construct AuthService
    // with explicit value.
    private val registrationPendingTokenService: RegistrationPendingTokenService? = null,
    // Phase C1.1 — extracted token-mint primitives. Defaulted nullable so
    // pre-extraction positional test fixtures keep compiling; production
    // wiring is via Spring DI. When null, we fall back to a synthesised
    // local instance constructed from the same deps already injected here,
    // preserving exact pre-extraction behaviour for any test that didn't
    // bother passing one in.
    private val refreshTokenIssuer: RefreshTokenIssuer? = null,
    // Phase C1.2 — extracted refresh-rotation flow. Same nullable-defaulted
    // pattern; when null, we synthesise an instance from already-injected
    // deps so AuthServiceTest mocks (which never bothered passing it)
    // continue to exercise the original behaviour.
    private val refreshTokenService: RefreshTokenService? = null,
    // Phase C1.3 — extracted OTP request path.
    private val otpSendService: OtpSendService? = null,
    // Phase C1.4 — token issuance + staff-provider gating.
    private val tokenIssuanceService: TokenIssuanceService? = null,
    // Phase C1.5 — staff login + OTP + password-set.
    private val staffAuthService: StaffAuthService? = null,
    // Phase staff-MFA — only used to construct the StaffAuthService fallback (never in prod, where
    // the real StaffAuthService bean is injected). Nullable so positional test ctors stay valid.
    private val staffMfaService: com.qleex.auth.mfa.StaffMfaService? = null,
    private val breachedPasswordChecker: com.qleex.auth.staff.BreachedPasswordChecker? = null,
    // Phase C1.6 — user-creation + registration flow. Same nullable-defaulted
    // contract; when null we synthesise an instance from already-injected deps
    // so positional test fixtures keep exercising the original behaviour.
    private val registrationService: RegistrationService? = null,
    // Magic-link passwordless sign-in. Nullable-defaulted per the established
    // positional-test-fixture contract; production wiring is via Spring DI.
    private val magicLinkService: com.qleex.auth.magiclink.MagicLinkService? = null,
    private val magicLinkEmailService: com.qleex.notifications.transport.MagicLinkEmailService? = null,
    // T2.4 — registration-time stub claim ("Вы [имя]?"). Nullable-defaulted per the same contract;
    // when either is null (or the flag is off) the preview is simply omitted and behaviour is
    // identical to pre-feature. Production wiring is via Spring DI.
    private val stubClaimService: com.qleex.clientnotes.StubClaimService? = null,
    private val stubClaimProperties: com.qleex.clientnotes.StubClaimProperties? = null,
) {
    private val log = org.slf4j.LoggerFactory.getLogger(AuthService::class.java)
    companion object {
        val BLOCKED_STATUSES = setOf(UserStatus.SUSPENDED, UserStatus.BANNED, UserStatus.DELETED)

        // Phase C1.4 — canonical STAFF_* sets moved to TokenIssuanceService
        // companion (with the init-block defaults-secure assertion). Aliased
        // here for the issueTokensForUser internal path + AuthServiceTest
        // that already referenced them under the AuthService namespace.
        val STAFF_BLOCKED_PROVIDERS get() = TokenIssuanceService.STAFF_BLOCKED_PROVIDERS
        val STAFF_ALLOWED_PROVIDERS get() = TokenIssuanceService.STAFF_ALLOWED_PROVIDERS

        // Phase C1.5 — COMMON_WEAK_PASSWORDS moved to StaffAuthService.
    }

    // Phase C1.3 — OTP REQUEST path lives in OtpSendService. Same lazy
    // fallback pattern as the other extractions.
    private val otpSender: OtpSendService by lazy {
        otpSendService ?: OtpSendService(
            otpCodeService = otpCodeService,
            phoneCodeDeliveryService = phoneCodeDeliveryService,
            otpEmailService = otpEmailService,
            auditService = auditService,
            objectMapper = objectMapper,
            meterRegistry = meterRegistry,
            otpCooldownSeconds = otpCooldownSeconds,
            otpTtlSeconds = otpTtlSeconds,
        )
    }

    fun requestPhoneOtp(
        phone: String,
        channel: DeliveryChannel = DeliveryChannel.TELEGRAM,
    ): PhoneOtpResponseDto = otpSender.requestPhoneOtp(phone, channel)

    @Transactional
    fun verifyPhoneOtp(
        dto: PhoneOtpVerifyDto,
        context: AccountContext = AccountContext.CLIENT,
        legalContext: LegalRegistrationContext? = null,
    ): AuthVerifyResponseDto = verifyOtpAndIssueTokens(
        PhoneNormalizer.normalize(dto.phone), dto.code, dto.deviceId,
        OtpType.PHONE, AuthProvider.PHONE, context, legalContext,
    )

    fun requestEmailOtp(email: String, master: Boolean = false) = otpSender.requestEmailOtp(email, master)

    @Transactional
    fun verifyEmailOtp(
        dto: EmailOtpVerifyDto,
        context: AccountContext = AccountContext.CLIENT,
        legalContext: LegalRegistrationContext? = null,
    ): AuthVerifyResponseDto = verifyOtpAndIssueTokens(
        EmailNormalizer.normalize(dto.email), dto.code, dto.deviceId,
        OtpType.EMAIL, AuthProvider.EMAIL, context, legalContext,
    )

    /**
     * Issue a magic-link to [email] and send it. Always sends for any valid email
     * (unified sign-in/sign-up; the account is created on verify) — constant
     * behaviour, so there is no account-existence enumeration channel. Cooldown /
     * rate-limit may throw (per-identifier; reveals nothing about existence).
     * The link target is the trusted-Host-derived client/master base + a URL
     * **fragment** token (`#token=`) so the credential never reaches server logs
     * or the Referer header.
     */
    fun requestMagicLink(
        email: String,
        context: AccountContext,
        requestIpPrefix: String?,
        userAgent: String?,
        locale: java.util.Locale,
    ) {
        val svc = magicLinkService ?: error("MagicLinkService not wired")
        val emailSvc = magicLinkEmailService ?: error("MagicLinkEmailService not wired")
        val normalized = EmailNormalizer.normalize(email)
        val issued = svc.issue(normalized, context, requestIpPrefix, userAgent)
        val base = if (context == AccountContext.MASTER) {
            appUrlProperties.masterUrl("/auth/magic")
        } else {
            appUrlProperties.clientUrl("/auth/magic")
        }
        try {
            emailSvc.sendMagicLink(to = normalized, loginUrl = "$base#token=${issued.rawToken}", locale = locale, master = context == AccountContext.MASTER)
        } catch (e: Exception) {
            // issue() committed in REQUIRES_NEW; if the email never went out, cancel the
            // orphan token so it doesn't burn the per-identifier cooldown / request-window
            // quota for a link the user never received. Best-effort — the 10-min cleanup
            // sweep is the backstop. Rethrow so the caller still sees a failure (500).
            runCatching { svc.deleteByRawToken(issued.rawToken) }
            meterRegistry.counter("auth.magic_link.send_failed").increment()
            log.warn("Magic-link email send failed for {} — token cancelled: {}", maskIdentifier(normalized), e.message)
            throw e
        }
        auditService.log(
            action = "MAGIC_LINK_REQUESTED",
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("identifier" to maskIdentifier(normalized))),
        )
        meterRegistry.counter("auth.magic_link.requested").increment()
    }

    /**
     * Consume a magic-link token and issue tokens. The token's stored
     * `account_context` is AUTHORITATIVE (the client cannot influence it). Staff
     * are hard-blocked here explicitly — EMAIL is staff-allowed for OTP so the
     * provider-based gate in [issueTokensForUser] does NOT cover this path. New
     * users with no legal-consent bundle get `registration_pending` (same
     * two-stage flow as OTP). All consume failures surface as a generic 401.
     */
    @Transactional
    fun verifyMagicLink(
        rawToken: String,
        deviceId: String?,
        requestIpPrefix: String?,
        userAgent: String?,
        legalContext: LegalRegistrationContext? = null,
    ): AuthVerifyResponseDto {
        val svc = magicLinkService ?: error("MagicLinkService not wired")
        // Audit + counter on failure so brute-force / scanner consumption is visible
        // to SIEM (the AuditEventWriter listener fires AFTER_COMPLETION, so the row
        // persists even though rethrowing rolls this @Transactional back). consume()
        // itself is REQUIRES_NEW, so single-use is preserved regardless of rollback.
        val consumed = try {
            svc.consume(rawToken, requestIpPrefix, userAgent)
        } catch (e: org.springframework.security.authentication.BadCredentialsException) {
            auditService.log(
                action = "MAGIC_LINK_VERIFY_FAILED",
                entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(emptyMap<String, String>()),
            )
            meterRegistry.counter("auth.magic_link.verify_failed").increment()
            throw e
        }
        val identifier = EmailNormalizer.normalize(consumed.identifier)

        val outcome = findOrCreateUserOrPending(AuthProvider.EMAIL, identifier, consumed.accountContext, legalContext)
        val response = when (outcome) {
            is RegistrationOutcome.Existing -> {
                rejectStaffMagicLink(outcome.user)
                issueTokensForUser(outcome.user, deviceId, otpType = null, provider = AuthProvider.EMAIL, isNewUser = false, emitOtpVerifiedAudit = false)
            }
            // A brand-new user is created with role = context.toRole() (CLIENT/MASTER),
            // never staff, so no staff check is needed on this branch.
            is RegistrationOutcome.NewCreated ->
                issueTokensForUser(outcome.user, deviceId, otpType = null, provider = AuthProvider.EMAIL, isNewUser = true, emitOtpVerifiedAudit = false)
            is RegistrationOutcome.NewPending ->
                AuthVerifyResponseDto.pending(outcome.rawToken, outcome.expiresInSeconds)
        }

        // `outcome` distinguishes a real login from a consumed-but-not-logged-in
        // pending registration — without it MAGIC_LINK_VERIFIED reads as a login
        // for the NewPending branch (mirrors OTP_VERIFIED's outcome metadata).
        auditService.log(
            action = "MAGIC_LINK_VERIFIED",
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "identifier" to maskIdentifier(identifier),
                    "deviceMismatch" to consumed.deviceMismatch,
                    "outcome" to when (outcome) {
                        is RegistrationOutcome.Existing -> "LOGIN"
                        is RegistrationOutcome.NewCreated -> "REGISTERED"
                        is RegistrationOutcome.NewPending -> "REGISTRATION_PENDING"
                    },
                ),
            ),
        )
        meterRegistry.counter("auth.magic_link.verified").increment()
        if (consumed.deviceMismatch) {
            // Soft signal: the link was opened from a different IP-prefix/UA than it
            // was requested from. Never blocks (links are often opened in a separate
            // mail-app browser); the count feeds the abuse dashboard. issueTokensForUser
            // already sends the count-based new-device email separately.
            auditService.log(
                action = "MAGIC_LINK_DEVICE_MISMATCH",
                entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("identifier" to maskIdentifier(identifier))),
            )
            meterRegistry.counter("auth.magic_link.device_mismatch").increment()
        }
        return response
    }

    private fun rejectStaffMagicLink(user: User) {
        if (user.role.isStaff) {
            auditService.log(
                action = "MAGIC_LINK_STAFF_BLOCKED",
                actorId = user.id,
                entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("role" to user.role.name)),
            )
            meterRegistry.counter("auth.magic_link.staff_blocked", "role", user.role.name).increment()
            throw BadCredentialsException("Authentication failed")
        }
    }

    // Phase C1.5 — staff login + OTP + password-set moved to StaffAuthService.
    // emailForUser helper moved with it (private to StaffAuthService — only
    // caller was setStaffPassword for the password-changed alert email).
    // Cleanup 2026-06: legacy one-shot staffLogin + staffEmailOtpLogin removed
    // (the only staff sign-in is now the chained password→email-OTP flow).

    // New chained staff login (email+password → email-OTP).
    fun staffLoginStep1(email: String, password: String, deviceId: String?, audience: StaffAudience): StaffLoginStep1Result =
        staff.staffLoginStep1(email, password, deviceId, audience)

    fun staffLoginVerify(preAuthToken: String, code: String, deviceId: String?): StaffLoginVerifyResult =
        staff.staffLoginVerify(preAuthToken, code, deviceId)

    fun staffLoginWebauthnOptions(preAuthToken: String): String =
        staff.staffLoginWebauthnOptions(preAuthToken)

    fun staffLoginWebauthnVerify(preAuthToken: String, assertionJson: String, deviceId: String?): StaffLoginVerifyResult =
        staff.staffLoginWebauthnVerify(preAuthToken, assertionJson, deviceId)

    fun staffLoginRecovery(preAuthToken: String, recoveryCode: String, deviceId: String?): StaffLoginVerifyResult =
        staff.staffLoginRecovery(preAuthToken, recoveryCode, deviceId)

    fun setStaffPassword(userId: UUID, rawPassword: String) =
        staff.setStaffPassword(userId, rawPassword)

    private fun verifyOtpAndIssueTokens(
        identifier: String,
        code: String,
        deviceId: String?,
        otpType: OtpType,
        provider: AuthProvider,
        context: AccountContext,
        legalContext: LegalRegistrationContext? = null,
    ): AuthVerifyResponseDto {
        if (!otpCodeService.verify(identifier, otpType, code)) {
            auditService.log(action = "OTP_VERIFY_FAILED", entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to otpType.name, "identifier" to maskIdentifier(identifier))))
            throw BadCredentialsException("Invalid OTP code")
        }

        // Branch on RegistrationOutcome — sealed exhaustive. Default path:
        // legalContext null → NewPending (frontend will route to consent
        // step). Legacy clients that bundle regData → NewCreated (strict
        // path created user immediately).
        return when (val outcome = findOrCreateUserOrPending(provider, identifier, context, legalContext)) {
            is RegistrationOutcome.Existing -> issueTokensForUser(
                outcome.user, deviceId, otpType, provider, isNewUser = false,
            )
            is RegistrationOutcome.NewCreated -> issueTokensForUser(
                outcome.user, deviceId, otpType, provider, isNewUser = true,
            )
            is RegistrationOutcome.NewPending -> {
                // No user created yet — OTP_VERIFIED audit row still fires (the
                // OTP itself was legitimately consumed) but we tag it with the
                // pending-handoff so audit-chain readers can correlate.
                // Include masked identifier so an operator can join this row
                // with the adjacent OTP_REQUESTED + REGISTRATION_PENDING_ISSUED
                // rows by identifier — without it the correlation needs a
                // 3-table join through the pending-token table.
                auditService.log(
                    action = "OTP_VERIFIED",
                    entityType = "AUTH",
                    metadata = objectMapper.writeValueAsString(
                        mapOf(
                            "type" to otpType.name,
                            "outcome" to "REGISTRATION_PENDING",
                            "identifier" to maskIdentifier(identifier),
                        ),
                    ),
                )
                // T2.4 — if this verified phone matches a master-created off-platform record, surface a
                // privacy-minimised preview so the frontend can show the "Вы [имя]?" plate. PHONE only
                // (the join key is the E.164); the user proved possession of this number via the OTP
                // just consumed above, so it describes their own footprint. Flag-gated, fail-open: a
                // preview hiccup must never block the signup the user is mid-flow on.
                val claimableStub = if (provider == AuthProvider.PHONE && stubClaimProperties?.enabled == true) {
                    runCatching { stubClaimService?.findClaimablePreview(identifier) }
                        .onFailure { log.warn("claimable-stub preview failed (non-fatal): {}", it.message) }
                        .getOrNull()
                } else {
                    null
                }
                AuthVerifyResponseDto.pending(outcome.rawToken, outcome.expiresInSeconds, claimableStub)
            }
        }
    }

    /**
     * Common tail for Existing / NewCreated outcomes: status check, audit,
     * refresh-token persistence, new-device notification, response build.
     * Extracted so the two branches above don't duplicate the 20-line block.
     *
     * `emitOtpVerifiedAudit`: emit the `OTP_VERIFIED` audit row. True for the
     * OTP verify paths (phone/email/telegram-init/google/apple). False when
     * called from `completePendingRegistration` — at /complete time the OTP
     * was already audited at verify time (the audit row was emitted with
     * `outcome=REGISTRATION_PENDING`), and the completion writes its own
     * `REGISTRATION_PENDING_COMPLETED` row with the correct provider.
     * Emitting a second OTP_VERIFIED here with `type: EMAIL` hardcoded would
     * mis-attribute the provider for phone/telegram/oauth completions.
     */
    private fun issueTokensForUser(
        user: User,
        deviceId: String?,
        otpType: OtpType?,
        provider: AuthProvider,
        isNewUser: Boolean,
        emitOtpVerifiedAudit: Boolean = true,
    ): AuthVerifyResponseDto {
        if (user.status in BLOCKED_STATUSES) throw BadCredentialsException("Authentication failed")
        // T1.1 — a STUB / merged-away tombstone has no legitimate login (see TokenIssuanceService,
        // the authoritative chokepoint). Inline fast-fail for defence-in-depth.
        if (user.contactKind == ContactKind.STUB || user.mergedIntoUserId != null) throw BadCredentialsException("Authentication failed")

        // Staff (SUPPORT / FINANCE / ADMIN / SUPER_ADMIN) must NEVER authenticate
        // via phone-OTP, Google OAuth, Apple OAuth, or Telegram. Staff use
        // email-OTP or staff email+password on admin.*/support.* sub-sites.
        //
        // Defence in depth:
        //  - PhoneAuthFeatureFlag.require(host) rejects phone-OTP from staff
        //    sub-sites at the controller layer
        //  - Stage 4 IdentityManagementService.rejectIfStaff prevents staff
        //    from ATTACHING Google/Apple/Telegram identities via the new
        //    /me/identities/connect/* surface
        //  - This service-layer block is the last line of defence: even if
        //    a staff account somehow acquires a Google/Apple/Telegram identity
        //    (legacy data, migration bug, race against the connect-side
        //    guard), attempting to LOG IN via that provider gets generic 401.
        //
        // Stage 4 discovery: previously this block covered only PHONE. The
        // staff-identity-as-login hole would open if Stage 4 connect were
        // built without extending this guard to GOOGLE/APPLE/TELEGRAM.
        // Logged as STAFF_OAUTH_LOGIN_BLOCKED for forensic traceability
        // (single audit action covers all four blocked providers; metadata
        // carries the specific provider).
        if (user.role.isStaff && provider in STAFF_BLOCKED_PROVIDERS) {
            val auditAction = if (provider == AuthProvider.PHONE) {
                "STAFF_PHONE_LOGIN_BLOCKED"
            } else {
                "STAFF_OAUTH_LOGIN_BLOCKED"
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
            // Keep the legacy phone-specific counter for dashboard continuity.
            if (provider == AuthProvider.PHONE) {
                meterRegistry.counter("auth.phone.staff_blocked", "role", user.role.name).increment()
            }
            throw BadCredentialsException("Authentication failed")
        }

        meterRegistry.counter("auth.logins", "provider", provider.name).increment()
        if (emitOtpVerifiedAudit && otpType != null) {
            auditService.log(action = "OTP_VERIFIED", actorId = user.id, entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(mapOf("type" to otpType.name)))
        }

        val rawRefreshToken = generateRawToken()
        val savedRt = saveRefreshToken(user, rawRefreshToken, deviceId)

        // PR-10 — fire the new-device security email (async). Captures IP / UA /
        // geoname header from the current request via Spring's RequestContextHolder
        // so background callers (none today, but defensive against future cron-
        // initiated logins) get nulls and the notifier degrades gracefully.
        // Notifier itself does the count check + skip-fast for users without a
        // verified email; here we just hand it the context.
        notifyNewDeviceLoginIfApplicable(user, deviceId)

        val tokens = TokenResponseDto(
            accessToken = jwtService.generateAccessToken(user, savedRt.sessionId),
            refreshToken = rawRefreshToken,
            isNewUser = isNewUser,
        )
        // Server-driven next-step hint: new users → name step (collect display
        // name + demographics); existing users → home.
        val next = if (isNewUser) AuthVerifyResponseDto.NEXT_NAME else AuthVerifyResponseDto.NEXT_HOME
        return AuthVerifyResponseDto.authenticated(tokens, next)
    }

    /**
     * Publishes [NewDeviceLoginEvent]; the listener is annotated
     * `@TransactionalEventListener(AFTER_COMMIT)` so:
     *  - the count(refresh_tokens) query inside the listener sees the
     *    just-saved RT row (running it inside the open tx would race against
     *    READ_COMMITTED visibility and the query would return 0 → silent miss),
     *  - a rolled-back tx silently drops the event (no ghost security alert
     *    for a login that didn't actually commit).
     *
     * Request-context capture (IP / UA / geoname header) happens HERE on the
     * request thread because the request lifecycle ends before the AFTER_COMMIT
     * listener fires. ClientIpResolver is used (NOT request.remoteAddr) so
     * X-Forwarded-For from nginx is honoured — without it every prod email
     * would show "IP: 127.0.0.1".
     */
    private fun notifyNewDeviceLoginIfApplicable(user: User, deviceId: String?) {
        val publisher = applicationEventPublisher ?: return
        try {
            val attrs = RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes
            val request = attrs?.request
            val clientIp = request?.let { clientIpResolver?.resolve(it) }
            val userAgent = request?.getHeader("User-Agent")
            val geonameHeader = request?.getHeader(GeoIpResolver.GEONAME_HEADER)?.toLongOrNull()
            publisher.publishEvent(
                NewDeviceLoginEvent(user, deviceId, clientIp, userAgent, geonameHeader, Instant.now(clock)),
            )
        } catch (e: Exception) {
            // Belt-and-braces — capture phase mustn't break the auth response.
            // Listener's own try/catch handles SES errors.
            log.warn("notifyNewDeviceLoginIfApplicable: dispatch failed; auth response unaffected. cause={}", e.message)
        }
    }

    // Phase C1.2 — refresh-rotation flow lives in RefreshTokenService. The
    // synthesised fallback keeps AuthServiceTest fixtures working with
    // their existing positional constructor without changes.
    private val rotation: RefreshTokenService by lazy {
        refreshTokenService ?: RefreshTokenService(
            refreshTokenRepository = refreshTokenRepository,
            refreshTokenReuseService = refreshTokenReuseService,
            accessTokenBlocklistService = accessTokenBlocklistService,
            auditService = auditService,
            jwtService = jwtService,
            objectMapper = objectMapper,
            issuer = issuer,
            meterRegistry = meterRegistry,
            clock = clock,
        )
    }

    // Belt-and-suspenders @Transactional. Production path (Spring DI):
    // refreshTokenService is the @Service bean, so the inner method's
    // @Transactional fires via CGLIB proxy and this outer annotation
    // becomes a no-op under Propagation.REQUIRED (same exception list,
    // same propagation — outcomes identical). Test/fallback path:
    // refreshTokenService=null triggers the lazy fallback which
    // synthesises a raw instance Spring AOP cannot proxy, so the
    // inner @Transactional is silently skipped. THIS annotation is the
    // authoritative transactional boundary for that path.
    // The exception list MUST stay in sync with RefreshTokenService.refresh: this
    // is the OUTER, physical boundary, so its rules win. Omitting
    // RefreshSurfaceMismatchException here would roll the transaction back on a
    // failure the whole design treats as recoverable.
    @Transactional(
        noRollbackFor = [
            BadCredentialsException::class,
            RefreshGraceConflictException::class,
            RefreshSurfaceMismatchException::class,
        ],
    )
    fun refresh(dto: RefreshRequestDto, requestSurface: AuthSurface? = null): TokenResponseDto =
        rotation.refresh(dto, requestSurface)

    /** Server side of logout — revokes the session behind [rawRefreshToken]. See
     *  [RefreshTokenService.logout]. Annotated for the same reason as [refresh]:
     *  on the fallback path the inner @Transactional cannot be proxied. */
    @Transactional
    fun logout(rawRefreshToken: String): Boolean = rotation.logout(rawRefreshToken)

    // Phase C1.6 — user-creation + registration flow lives in
    // RegistrationService. Lazy fallback synthesises an instance from the
    // already-injected deps so positional test fixtures stay compatible.
    private val registration: RegistrationService by lazy {
        registrationService ?: RegistrationService(
            consentService = consentService,
            auditService = auditService,
            objectMapper = objectMapper,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            appUrlProperties = appUrlProperties,
            meterRegistry = meterRegistry,
            clock = clock,
            legalGateService = legalGateService,
            legalDocumentService = legalDocumentService,
            legalDocumentRepository = legalDocumentRepository,
            lifecycleEmailService = lifecycleEmailService,
            registrationPendingTokenService = registrationPendingTokenService,
        )
    }

    @Transactional
    fun findOrCreateUser(
        provider: AuthProvider,
        providerUserId: String,
        context: AccountContext = AccountContext.CLIENT,
    ): Pair<User, Boolean> = registration.findOrCreateUser(provider, providerUserId, context)

    /**
     * Wrapper around [findOrCreateUser] that enforces the legal-document
     * acceptance gate (Guardrail 1). When this call results in a brand-new
     * user (`isNewUser=true`):
     *   1. [LegalGateService.assertAcceptanceComplete] validates the
     *      mandatory acceptance set + 18+ self-declaration; throws
     *      [BusinessRuleException] with a precise reason on any defect.
     *   2. Demographics from the [LegalRegistrationContext] are persisted
     *      on the freshly-saved user (gender / birthDate / immutable
     *      ageDeclaredAt timestamp).
     *   3. [LegalDocumentService.recordAcceptance] writes one immutable
     *      `user_legal_acceptances` row per accepted document with the
     *      full audit trail (Guardrail 2: ip / ua / requestId).
     *
     * Returning users (existing identity) skip the gate — re-acceptance
     * for outdated versions is handled separately via the Sprint 4
     * re-acceptance modal.
     *
     * Code paths that legitimately must NOT register users (admin seed,
     * test fixtures) keep using the bare [findOrCreateUser] which has
     * no legal gate. The six first-time-create code paths (phone-verify,
     * email-verify, telegram-initData, telegram-deep-link, google,
     * apple) all route through THIS method.
     */
    @Transactional
    fun findOrCreateUserWithLegalGate(
        provider: AuthProvider,
        providerUserId: String,
        context: AccountContext = AccountContext.CLIENT,
        legalContext: LegalRegistrationContext?,
    ): Pair<User, Boolean> =
        registration.findOrCreateUserWithLegalGate(provider, providerUserId, context, legalContext)

    /**
     * Non-throwing variant of [findOrCreateUserWithLegalGate]. Returns a
     * [RegistrationOutcome] sealed value:
     *
     *  - **Existing**: identity row found, no creation needed.
     *  - **NewCreated**: identity row absent AND [legalContext] present → user
     *    created via the legacy strict path (legal docs validated, V25 chain
     *    row written, welcome-email sent for EMAIL+CLIENT).
     *  - **NewPending**: identity row absent AND [legalContext] null → opaque
     *    pending-token issued via [RegistrationPendingTokenService.issue].
     *    The caller (verify method) returns this raw token to the client;
     *    client POSTs back to `/auth/registration/complete` with the full
     *    legal-acceptance bundle. This is the default path since 2026-05-23
     *    when [registrationPendingTokenService] is wired (production always).
     *
     * Cached legacy clients that still bundle `registrationData` on verify
     * land in the **NewCreated** branch — the strict path in
     * [findOrCreateUserWithLegalGate] creates the user immediately. This is
     * the backwards-compat fallthrough so old clients don't break.
     *
     * All paths execute in the caller's transaction (REQUIRED) so OTP consume
     * + audit row + outcome computation are atomic — no audit-chain hole if
     * any step fails.
     */
    @Transactional
    fun findOrCreateUserOrPending(
        provider: AuthProvider,
        providerUserId: String,
        context: AccountContext = AccountContext.CLIENT,
        legalContext: LegalRegistrationContext?,
    ): RegistrationOutcome =
        registration.findOrCreateUserOrPending(provider, providerUserId, context, legalContext)

    /**
     * Stage 2 of the two-stage registration flow — consumes a pending token
     * issued by a prior verify call and creates the user via the legacy strict
     * path (legal docs validated, V25 chain row, welcome-email).
     *
     * Marketing consent is captured **in the same transaction** as user
     * creation (plan AD-8): no fire-and-forget POST, no drift between auth
     * state and consent state.
     *
     * Endpoint: `POST /api/v1/auth/registration/complete` (see [AuthController]).
     */
    @Transactional
    fun completePendingRegistration(
        dto: RegistrationCompleteDto,
        ip: String?,
        ua: String?,
        request: jakarta.servlet.http.HttpServletRequest? = null,
    ): AuthVerifyResponseDto {
        // Stages 1-4 (consume, server-authoritative age check, gated create,
        // marketing consent, completion audit) live in RegistrationService.
        // Stage 5 — the shared issueTokensForUser tail — stays here so it is
        // not duplicated from the OTP-verify path. Both run inside this single
        // @Transactional so OTP consume + audit + token issue remain atomic.
        val completed = registration.completePendingRegistrationCore(dto, ip, ua, request)
        return issueTokensForUser(
            completed.user, dto.deviceId,
            otpType = null,
            provider = completed.provider,
            isNewUser = true,
            emitOtpVerifiedAudit = false,
        )
    }

    /**
     * Login-only: find existing user by provider+identifier across ANY accountContext.
     * Used for admin/support login where the user may have been created as CLIENT or MASTER.
     * Does NOT create new accounts — returns null if user not found.
     */
    fun findExistingUserAnyContext(
        provider: AuthProvider,
        providerUserId: String,
    ): User? {
        val identity = userAuthIdentityRepository.findByProviderAndProviderUserId(provider, providerUserId)
        return identity?.user
    }

    /**
     * Token-mint chokepoint for all non-OTP providers (OAuth, Telegram).
     * The OTP path goes through [issueTokensForUser] instead — both apply
     * the same staff-block gate via [STAFF_BLOCKED_PROVIDERS]:
     *  - PHONE → blocked in issueTokensForUser
     *  - GOOGLE / APPLE / TELEGRAM → blocked here (Stage 4 closure of the
     *    staff-OAuth-as-login bypass — see KDoc on STAFF_BLOCKED_PROVIDERS)
     *  - EMAIL → ALSO blocked here (cleanup 2026-06): only StaffAuthService's
     *    dedicated password→email-OTP flow passes allowStaffEmail=true, so the
     *    client email-OTP + magic-link paths mint no tokens for a staff role.
     *
     * Callers MUST pass the actual login provider so the gate fires.
     * Defence in depth on TOP of Stage 4's
     * IdentityManagementService.rejectIfStaff (which prevents attaching
     * the identity in the first place).
     */
    // Phase C1.4 — token issuance + staff-provider gating moved to
    // TokenIssuanceService. Lazy fallback synthesises an instance from the
    // already-injected deps so positional test fixtures stay compatible.
    private val tokenIssuer: TokenIssuanceService by lazy {
        tokenIssuanceService ?: TokenIssuanceService(
            issuer = issuer,
            jwtService = jwtService,
            consentService = consentService,
            auditService = auditService,
            objectMapper = objectMapper,
            meterRegistry = meterRegistry,
        )
    }

    private val staff: StaffAuthService by lazy { staffAuthService ?: synthesizeFallbackStaffAuthService() }

    /**
     * Synthesise a StaffAuthService when the real bean was not injected — which by design
     * happens ONLY in unit tests (AuthServiceTest constructs AuthService without it). In prod
     * the bean is always injected, so this must never run; it logs loudly and uses a random
     * per-boot secret (NOT a source-visible constant) so that even if it were somehow hit
     * outside tests, the staff pre-auth token could not be forged from knowledge of the source.
     */
    private fun synthesizeFallbackStaffAuthService(): StaffAuthService {
        log.warn(
            "StaffAuthService bean was not injected — synthesising a fallback with a random " +
                "per-boot secret. Expected ONLY in tests; seeing this in a deployed environment " +
                "means staff pre-auth token wiring is broken.",
        )
        return StaffAuthService(
            userAuthIdentityRepository = userAuthIdentityRepository,
            userRepository = userRepository,
            refreshTokenRepository = refreshTokenRepository,
            otpCodeService = otpCodeService,
            otpSendService = otpSender,
            staffOtpPendingTokenService = com.qleex.common.security.HmacTokenService(
                secret = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID(),
                parser = com.qleex.auth.staff.StaffOtpPendingPayloadParser,
                clock = clock,
            ),
            passwordEncoder = passwordEncoder,
            staffAuthProperties = staffAuthProperties,
            appUrlProperties = appUrlProperties,
            lifecycleEmailService = lifecycleEmailService,
            tokenIssuance = tokenIssuer,
            auditService = auditService,
            objectMapper = objectMapper,
            meterRegistry = meterRegistry,
            clock = clock,
            staffMfaService = staffMfaService!!, // present whenever this fallback path is exercised
            breachedPasswordChecker = breachedPasswordChecker!!,
        )
    }

    fun generateTokens(
        user: User,
        deviceId: String?,
        provider: AuthProvider,
        isNewUser: Boolean = false,
    ): TokenResponseDto = tokenIssuer.generateTokens(user, deviceId, provider, isNewUser)

    // Phase C1.1 — token-mint primitives moved to RefreshTokenIssuer. The
    // synthesised fallback below preserves exact pre-extraction behaviour
    // when a test fixture constructed AuthService without passing the new
    // dep; production wiring always provides the Spring-managed bean.
    private val issuer: RefreshTokenIssuer by lazy {
        refreshTokenIssuer ?: RefreshTokenIssuer(
            refreshTokenRepository = refreshTokenRepository,
            clock = clock,
            refreshTokenExpiration = refreshTokenExpiration,
            sessionMetadataService = sessionMetadataService,
            clientIpResolver = clientIpResolver,
        )
    }

    fun generateRawToken(): String = issuer.generateRawToken()

    fun saveRefreshToken(
        user: User,
        rawToken: String,
        deviceId: String?,
        inheritSessionId: UUID? = null,
    ): RefreshToken = issuer.saveRefreshToken(user, rawToken, deviceId, inheritSessionId)

    // Delegate to the shared [IdentifierMasker] — the maskIdentifier-format
    // is load-bearing for the V25 audit hash chain. See IdentifierMasker.kt
    // for the F18 rationale + the two pinning tests.
    private fun maskIdentifier(id: String): String = IdentifierMasker.mask(id)

    private fun hashToken(token: String): String = issuer.hashToken(token)
}
