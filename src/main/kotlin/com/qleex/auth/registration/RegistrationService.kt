package com.qleex.auth.registration

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.IdentifierMasker
import com.qleex.auth.dto.RegistrationCompleteDto
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.consent.ConsentService
import com.qleex.consent.dto.UpdateConsentDto
import com.qleex.consent.enums.ConsentDecision
import com.qleex.legal.LegalDocumentService
import com.qleex.legal.LegalGateService
import com.qleex.legal.LegalRegistrationContext
import com.qleex.legal.enums.AcceptanceMode
import com.qleex.legal.enums.LegalDocumentType
import com.qleex.legal.repository.LegalDocumentRepository
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant

/**
 * Phase C1.6 — user-creation + registration flow, extracted verbatim from
 * [com.qleex.auth.AuthService] so the coordinator keeps only OTP-verify
 * orchestration and the shared token-issuance tail.
 *
 * Owns the four registration entry points:
 *  - [findOrCreateUser] — bare create (no legal gate; admin seed / fixtures).
 *  - [findOrCreateUserWithLegalGate] — gated create + demographics + acceptance
 *    rows + welcome email (the six first-time-create paths route here).
 *  - [findOrCreateUserOrPending] — non-throwing variant returning a
 *    [RegistrationOutcome] (Existing / NewCreated / NewPending).
 *  - [completePendingRegistrationCore] — stage 2 of the two-stage flow up to
 *    (but excluding) token issuance; returns the created user + provider so the
 *    coordinator can run its shared `issueTokensForUser` tail in the same tx.
 *
 * Behaviour is identical to the pre-extraction AuthService methods; only
 * `maskIdentifier(x)` is inlined to its underlying [IdentifierMasker.mask].
 */
@Service
class RegistrationService(
    private val consentService: ConsentService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val appUrlProperties: AppUrlProperties,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    private val legalGateService: LegalGateService,
    private val legalDocumentService: LegalDocumentService,
    private val legalDocumentRepository: LegalDocumentRepository,
    private val lifecycleEmailService: LifecycleEmailService,
    // Two-stage registration dep — nullable to mirror AuthService's
    // defaulted-null contract: completePendingRegistrationCore throws if absent
    // and findOrCreateUserOrPending falls back to the legacy strict path.
    private val registrationPendingTokenService: RegistrationPendingTokenService? = null,
    // T2.4 — registration-time stub claim ("Вы [имя]?"). Nullable-defaulted per the same contract;
    // when either is null (or the flag/answer is off) no claim runs and behaviour is pre-feature.
    private val stubClaimService: com.qleex.clientnotes.StubClaimService? = null,
    private val stubClaimProperties: com.qleex.clientnotes.StubClaimProperties? = null,
) {
    private val log = org.slf4j.LoggerFactory.getLogger(RegistrationService::class.java)

    /** Created user + login provider, handed back so the coordinator can run
     *  its shared token-issuance tail (`issueTokensForUser`) in the same tx. */
    data class CompletedRegistration(val user: User, val provider: AuthProvider)

    @Transactional
    fun findOrCreateUser(
        provider: AuthProvider,
        providerUserId: String,
        context: AccountContext = AccountContext.CLIENT,
    ): Pair<User, Boolean> {
        val existingIdentity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(provider, providerUserId, context)
        if (existingIdentity != null) {
            return Pair(existingIdentity.user, false)
        }

        // The uq_identity_provider_userid_context UNIQUE constraint races two concurrent
        // first-time auth requests (e.g. user double-taps the Telegram deep-link). The
        // winning thread commits its INSERTs; the loser surfaces DataIntegrityViolationException.
        // We translate it into a retryable BusinessRuleException so GlobalExceptionHandler
        // returns 409, not 500. The @Transactional rollback discards the loser's orphan
        // User row, and the client's retry hits the existingIdentity != null fast path.
        // Capture the signup channel for attribution (immutable; V24). Only set here,
        // on the brand-new-user branch — the existing-identity path returned early above.
        val user = userRepository.save(
            User(role = context.toRole(), accountContext = context, registrationProvider = provider),
        )
        try {
            userAuthIdentityRepository.save(
                UserAuthIdentity(
                    user = user,
                    provider = provider,
                    providerUserId = providerUserId,
                    verified = true,
                    accountContext = context,
                ),
            )
        } catch (ex: org.springframework.dao.DataIntegrityViolationException) {
            log.info(
                "findOrCreateUser race: another request created the identity first " +
                    "(provider={}, context={}); rolling back orphan user save and surfacing as 409 retry.",
                provider, context,
            )
            throw BusinessRuleException(
                "Параллельный запрос — повторите попытку",
                ErrorCode.CONCURRENT_MODIFICATION,
            )
        }
        auditService.log(action = "USER_REGISTERED", actorId = user.id, entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(mapOf("provider" to provider.name, "context" to context.name)))
        return Pair(user, true)
    }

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
    ): Pair<User, Boolean> {
        // Self-invocation: findOrCreateUser's @Transactional is bypassed here (same-bean
        // call, no proxy hop) — it runs in THIS method's transaction. Correct only while
        // findOrCreateUser stays Propagation.REQUIRED. Do NOT switch it to REQUIRES_NEW/
        // MANDATORY without routing through the proxy (or splitting into a separate bean).
        val (user, isNewUser) = findOrCreateUser(provider, providerUserId, context)
        if (!isNewUser) return Pair(user, false)

        val ctx = legalContext
            ?: throw BusinessRuleException(
                "Регистрация требует принятия пользовательского соглашения и согласия на обработку ПДн",
            )

        // Gate: throws on any defect (missing mandatory type, ageDeclared=false,
        // birthDate < 18, document ID mismatch). Returns the resolved doc list
        // so the recorder doesn't have to re-fetch — closes the race window
        // where a doc could be deprecated between gate and recorder reads.
        val resolvedDocs = legalGateService.assertAcceptanceComplete(
            acceptedDocumentIds = ctx.acceptedDocumentIds,
            ageDeclared = ctx.ageDeclared,
            birthDate = ctx.birthDate,
            locale = ctx.locale,
        )

        // Demographics persistence (V39 user fields).
        ctx.gender?.let { user.gender = it }
        ctx.birthDate?.let { user.birthDate = it }
        // age_declared_at: timestamp of the binding 18+ declaration. Immutable
        // post-set — see WhoamiController.updateMe which never touches it.
        user.ageDeclaredAt = Instant.now(clock)
        userRepository.save(user)

        // Browse-wrap injection (2026-05-24 slim consent UX, iteration 2).
        //
        // The user clicked one mandatory checkbox (PD_CONSENT). The
        // visible footer disclosure on the consent screen («Создавая
        // аккаунт, вы подтверждаете, что ознакомлены с Условиями
        // использования и Политикой конфиденциальности») is the acceptance
        // act for TERMS (ГК ст.438 ч.3 conclusive action) + PRIVACY (152-ФЗ
        // ст.18.1 publication acknowledgement).
        //
        // We append current TERMS+PRIVACY documents server-side so the
        // audit trail records BOTH the click-wrap PD_CONSENT row AND the
        // browse-wrap T&C+Privacy rows — full forensic completeness with
        // distinct `acceptance_mode` per row (V65 field). Without this,
        // a future audit query for "what did this user accept?" would
        // miss T&C/Privacy entirely.
        val browseWrapDocs = LegalDocumentType.BROWSE_WRAP_AT_SIGNUP.mapNotNull { type ->
            // Skip if the type happens to also be in the click-wrap payload —
            // double-recording the same document would violate the one-act-
            // one-row invariant.
            if (resolvedDocs.any { it.type == type }) null
            else legalDocumentRepository.findCurrent(type, ctx.locale)
        }
        val allDocsToRecord = resolvedDocs + browseWrapDocs
        val modesByDocId = browseWrapDocs
            .mapNotNull { doc -> doc.id?.let { it to AcceptanceMode.BROWSE } }
            .toMap()

        // Atomic acceptance record + per-document audit event. Pass the
        // combined list so click-wrap (PD_CONSENT) and browse-wrap
        // (TERMS, PRIVACY) rows persist in the same transaction.
        legalDocumentService.recordAcceptanceForDocs(
            userId = requireNotNull(user.id) { "persisted user must have DB id at acceptance record time" },
            docs = allDocsToRecord,
            request = ctx.request,
            modesByDocId = modesByDocId,
        )

        // Welcome email — only when this signup gave us an email address. Phone-OTP signups
        // typically arrive without an email and a welcome can land later when the user adds
        // one in settings (separate flow, not yet implemented). Skip silently if no email.
        // Best-effort: a Postbox blip must not block account creation.
        // Аудит писем 2026-08-01: условие было `context == CLIENT`, поэтому мастер
        // после регистрации не получал приветствия ВООБЩЕ. У мастера свой следующий
        // шаг — довести профиль до состояния, в котором его находят в каталоге, —
        // поэтому у него собственный шаблон и ссылка ведёт в кабинет, а не в каталог.
        if (provider == AuthProvider.EMAIL &&
            (context == AccountContext.CLIENT || context == AccountContext.MASTER)
        ) {
            val isMaster = context == AccountContext.MASTER
            try {
                lifecycleEmailService.sendWelcome(
                    to = providerUserId,
                    locale = user.preferredLanguage.toLocale(),
                    userDisplayName = user.name ?: "",
                    catalogUrl = if (isMaster) {
                        appUrlProperties.masterUrl("/onboarding")
                    } else {
                        appUrlProperties.clientUrl("/masters")
                    },
                    master = isMaster,
                )
            } catch (e: Exception) {
                // Use the class-level `log` + pass `e` as the final arg so the
                // stack trace lands in the structured logging field (Logback
                // recognises a trailing Throwable). Earlier `e.message` lost
                // the stack trace AND created a redundant LoggerFactory
                // lookup on every new-user registration.
                log.warn("Failed to send welcome email for new userId={}", user.id, e)
            }
        }

        return Pair(user, true)
    }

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
    ): RegistrationOutcome {
        // Use the accountContext-aware lookup (matches what
        // findOrCreateUserWithLegalGate uses internally) so we don't false-
        // positive an existing identity from a different context.
        val existingIdentity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(provider, providerUserId, context)
        if (existingIdentity != null) {
            return RegistrationOutcome.Existing(existingIdentity.user)
        }

        return if (legalContext == null && registrationPendingTokenService != null) {
            // Two-stage path — issue pending token; user not created yet.
            // Frontend will POST `/auth/registration/complete` with the legal
            // bundle to finalise. Only path for clients that don't bundle
            // `registrationData` on verify (new FE).
            registrationPendingTokenService.issue(provider, providerUserId, context)
        } else {
            // Legacy strict path — either legalContext present (FE sent it,
            // user gets created immediately) OR no pending-token service wired
            // (test fixtures that construct AuthService positionally with
            // defaulted-null). In production, the service is always wired by
            // Spring DI.
            // Self-invocation: callee @Transactional bypassed (same-bean) — runs in this
            // method's tx. Safe only while findOrCreateUserWithLegalGate stays REQUIRED.
            val (user, _) = findOrCreateUserWithLegalGate(provider, providerUserId, context, legalContext)
            RegistrationOutcome.NewCreated(user)
        }
    }

    /**
     * Stage 2 of the two-stage registration flow — consumes a pending token
     * issued by a prior verify call and creates the user via the legacy strict
     * path (legal docs validated, V25 chain row, welcome-email).
     *
     * Marketing consent is captured **in the same transaction** as user
     * creation (plan AD-8): no fire-and-forget POST, no drift between auth
     * state and consent state.
     *
     * Returns the created user + provider; the coordinator
     * (`AuthService.completePendingRegistration`) runs the shared
     * `issueTokensForUser` tail in the same transaction. Token issuance is
     * deliberately NOT inside this method so the `issueTokensForUser` tail
     * stays shared with the OTP-verify path and is not duplicated.
     */
    @Transactional
    fun completePendingRegistrationCore(
        dto: RegistrationCompleteDto,
        ip: String?,
        ua: String?,
        request: jakarta.servlet.http.HttpServletRequest? = null,
    ): CompletedRegistration {
        val pendingService = registrationPendingTokenService
            ?: throw BusinessRuleException(
                "Two-stage registration is not configured on this instance.",
                ErrorCode.REGISTRATION_PENDING_INVALID,
            )

        val startedAt = Instant.now(clock)

        // (1) Consume — single-use; throws REGISTRATION_PENDING_INVALID / EXPIRED.
        val validated = pendingService.consume(dto.pendingToken)

        // (1.5) Server-authoritative age check (2026-05-24, second-iteration
        //       slim consent UX). Mandatory DOB field on /complete — UX always
        //       collects it. Under-18 fails closed HERE with the dedicated
        //       counter + AGE_DECLARATION_MISMATCH audit; a null DOB instead
        //       falls through to assertAcceptanceComplete which throws the
        //       generic BUSINESS_RULE "укажите дату рождения". Computed against
        //       `clock` (server time), NEVER trusting the client clock.
        //
        //       The 124-ФЗ / СанПиН basis means an under-18 user must not even
        //       reach the gate; we throw EARLY here with a dedicated audit
        //       counter so an alert can fire on attempted under-18 registration
        //       (potential fraud / mass-script attempts) without confusion with
        //       generic legal-gate rejections later.
        val dobOnPayload = dto.registrationData.birthDate
        if (dobOnPayload != null) {
            val today = java.time.LocalDate.now(clock)
            val ageYears = java.time.Period.between(dobOnPayload, today).years
            if (ageYears < 18) {
                meterRegistry.counter(
                    "auth.registration.age_declaration_mismatch",
                    "provider", validated.provider.name,
                ).increment()
                auditService.log(
                    action = AuditActions.AGE_DECLARATION_MISMATCH,
                    entityType = "AUTH",
                    metadata = objectMapper.writeValueAsString(
                        mapOf(
                            "provider" to validated.provider.name,
                            "identifier" to IdentifierMasker.mask(validated.providerUserId),
                            "computedAgeYears" to ageYears,
                        ),
                    ),
                )
                throw BusinessRuleException(
                    "Регистрация доступна с 18 лет.",
                    ErrorCode.AGE_DECLARATION_MISMATCH,
                )
            }
        }

        // (2) Build LegalRegistrationContext from the request body and run the
        //     legacy strict path. This throws (BusinessRuleException) if the
        //     acceptances are incomplete — that's the desired affirmative-act
        //     enforcement for ст.9 of 152-ФЗ.
        val legalCtx = LegalRegistrationContext(
            acceptedDocumentIds = dto.registrationData.acceptances.orEmpty(),
            ageDeclared = dto.registrationData.ageDeclared ?: false,
            birthDate = dto.registrationData.birthDate,
            gender = dto.registrationData.gender,
            // Pass the real request so `legalDocumentService.recordAcceptanceForDocs`
            // writes IP + UA into `user_legal_acceptances` — the evidentiary
            // record for 152-ФЗ ст.9 affirmative consent (Guardrail 2 audit
            // trail). Null-fallback supported in tests that don't have a real
            // servlet context.
            request = request,
        )
        // Self-invocation: callee @Transactional bypassed (same-bean) — runs in this
        // method's tx. Safe only while findOrCreateUserWithLegalGate stays REQUIRED.
        val (user, _) = try {
            findOrCreateUserWithLegalGate(
                validated.provider, validated.providerUserId, validated.accountContext, legalCtx,
            )
        } catch (ex: BusinessRuleException) {
            // Legal-gate rejection at /complete — likely incomplete legal-acceptance
            // bundle. Three forensic signals fire:
            //
            //   1. Counter (Micrometer, non-transactional) — survives rollback;
            //      powers RegistrationCompletionLegalGateRejectSpike alert.
            //   2. Audit row via AuditService.log — survives rollback because
            //      AuditEventWriter.handle uses AFTER_COMPLETION phase
            //      explicitly (see AuditService.kt:25-33 — same mechanism
            //      that keeps OTP_VERIFY_FAILED audits durable on rollback).
            //   3. Warn-log with masked identifier — operator-readable trail.
            //
            // The pending token rolled back to its pre-consume state when the
            // outer tx rolls back, so the user can retry /complete with a
            // corrected bundle within the remaining TTL.
            meterRegistry.counter(
                "auth.registration.complete.legal_gate_rejected",
                "provider", validated.provider.name,
                "code", ex.errorCode?.name ?: "BUSINESS_RULE",
            ).increment()
            auditService.log(
                action = AuditActions.REGISTRATION_PENDING_LEGAL_GATE_REJECTED,
                entityType = "AUTH",
                metadata = objectMapper.writeValueAsString(
                    mapOf(
                        "provider" to validated.provider.name,
                        "identifier" to IdentifierMasker.mask(validated.providerUserId),
                        "errorCode" to (ex.errorCode?.name ?: "BUSINESS_RULE"),
                    ),
                ),
                ipAddress = ip,
                userAgent = ua,
            )
            log.warn(
                "completePendingRegistration: legal-gate rejected provider={} maskedId={} code={}: {}",
                validated.provider, IdentifierMasker.mask(validated.providerUserId), ex.errorCode, ex.message,
            )
            throw ex
        }

        // (3) Marketing consent — same transaction. Default-no per 38-ФЗ.
        if (dto.marketingOptIn) {
            val deviceKey = dto.deviceId ?: "user:${user.id}"   // per-user sentinel when no device available
            consentService.updatePreferences(
                deviceId = deviceKey,
                userId = user.id,
                dto = UpdateConsentDto(marketing = ConsentDecision.GRANTED),
                ip = ip,
                ua = ua,
            )
        }

        // (3.5) T2.4 — claim ("Да, это я"): fold every off-platform record a master logged for this
        //       just-verified number into the fresh account, so those bookings surface immediately.
        //       Runs in THIS transaction (REQUIRED) — mandatory, because the repoint sets bookings.
        //       client_id = the survivor whose row is still uncommitted here, so a separate tx couldn't
        //       see it (FK would fail). Consequently a claim failure rolls the whole signup back
        //       atomically rather than committing a half-merge: the consumed pending token reverts with
        //       it (consume() is REQUIRED), so the user simply retries — never a partially-claimed
        //       account. The merge core is exhaustively schema-verified, so this path is near-unreachable.
        if (dto.claimStub && stubClaimProperties?.enabled == true && validated.provider == AuthProvider.PHONE) {
            // requireNotNull (not `?.`): the user clicked «Да, это я», so a silently-dropped claim
            // (service unwired while the flag is on) would be a confirmed-but-unexecuted action with no
            // error — surface it as a wiring failure instead. In production Spring DI wires both together.
            requireNotNull(stubClaimService) { "stub-claim flag is on but StubClaimService is not wired" }
                .claimByPhone(user, validated.providerUserId)
        }

        // (4) Audit + metric.
        val durationMs = Instant.now(clock).toEpochMilli() - startedAt.toEpochMilli()
        auditService.log(
            action = AuditActions.REGISTRATION_PENDING_COMPLETED,
            actorId = user.id,
            entityType = "AUTH",
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "provider" to validated.provider.name,
                    "isNewUser" to true,
                    "durationMs" to durationMs,
                    "marketingOptIn" to dto.marketingOptIn,
                ),
            ),
        )
        meterRegistry.counter(
            "auth.registration.pending.completed", "provider", validated.provider.name,
        ).increment()

        return CompletedRegistration(user, validated.provider)
    }
}
