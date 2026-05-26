package com.qleex.auth.sender

import com.qleex.audit.AuditService
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.common.security.HmacTokenService
import com.qleex.common.security.HmacTokenVerifyResult
import com.qleex.notifications.email.SuspiciousActivitySignals
import com.qleex.notifications.unsubscribe.UnsubscribeProperties
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Language
import com.qleex.users.repository.UserAuthIdentityRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Implements phone add / change / revert per Stage 3 of plan
 * `snazzy-swinging-river.md`. Mirror of
 * [com.qleex.notifications.email.EmailManagementService] adapted for the
 * SMS surface.
 *
 * 5 operations, all gated by [PhoneManagementProperties.enabled] at the
 * controller AND by staff-role rejection in this service:
 *
 *  - [requestAdd]     — user (no phone identity yet) requests OTP to a fresh
 *                       phone number. OTP issued via [OtpCodeService] (type=
 *                       PHONE_ADD), SMS sent by [SmsSender] directly (no TG-
 *                       Gateway routing — proving SIM possession is the point).
 *  - [verifyAdd]      — submit OTP, create UserAuthIdentity(PHONE, verified).
 *                       Rejects if number already verified by another user.
 *  - [requestChange]  — start replacement of existing verified phone. Sends OTP
 *                       to NEW number. Rate-limited (cooldown 48h since last
 *                       change ATTEMPT).
 *  - [confirmChange]  — submit OTP, swap UserAuthIdentity.providerUserId,
 *                       create pending_phone_changes row with 24h revert
 *                       window. SERIALIZABLE transaction; serialization
 *                       failures surface as HTTP 409 via
 *                       `GlobalExceptionHandler.handleSerializationConflict`
 *                       (emits `CONCURRENT_MODIFICATION` for all surfaces
 *                       surfaces — same retry semantics, intentional shared
 *                       envelope; see ErrorCode KDoc note). Caller (controller)
 *                       sends the alert SMS to OLD with the returned
 *                       [ChangeOutcome.revertToken].
 *  - [executeRevert]  — consume revert token atomically (single-use UPDATE-
 *                       RETURNING), rollback the identity.
 *
 * **Staff rejection** (per `phone-otp-client-master-only` memory note):
 * every operation calls [rejectIfStaff] first. Defense-in-depth on top of the
 * controller's host-based gating — even if a staff role somehow gets a phone
 * identity linked (legacy or migration bug), they can never use this surface.
 *
 * **PHONE_AUTH_ENABLED is NOT re-checked here** — the master flag is
 * orthogonal: phone-auth (login) and phone-management are independent
 * surfaces. The controller is annotated with `@ConditionalOnProperty
 * app.phone.management.enabled=true`; a deployment can run phone-management
 * with phone-auth-login off (e.g. a migration cohort that signed up via email
 * and wants to attach a phone for marketing-only notification).
 *
 * Re-auth gating happens at the controller via `com.qleex.auth.ReAuthService`.
 */
@Service
class PhoneManagementService(
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val pendingChangeRepository: PendingPhoneChangeRepository,
    private val otpCodeService: OtpCodeService,
    private val smsSender: SmsSender?,
    private val auditService: AuditService,
    private val managementProperties: PhoneManagementProperties,
    private val unsubscribeProperties: UnsubscribeProperties,
    private val clock: Clock = Clock.systemUTC(),
    // Tags `action` ∈ {add_request, add_verify, change_request,
    // change_confirm, revert_lookup, revert_execute} × `result` ∈
    // {success, rejected, tampered, error}. 6×4 = 24 series.
    private val meterRegistry: MeterRegistry? = null,
    // Phone-change suspicious-pattern detectors mirror the
    // email surface. Nullable + defaulted-last so existing positional
    // test fixtures (those that terminate before this parameter) keep
    // compiling. In any environment where management.enabled=true, the
    // detector is part of the security contract and the bean MUST be
    // wired; the init block below warns if it isn't.
    private val suspiciousActivitySignals: SuspiciousActivitySignals? = null,
) {
    private val log = LoggerFactory.getLogger(PhoneManagementService::class.java)
    private val rng = SecureRandom()

    init {
        // Defence-in-depth — refuse to start the phone-management surface when its
        // signing secret is empty. Same posture as EmailManagementService.init.
        if (managementProperties.enabled && unsubscribeProperties.secret.isBlank()) {
            throw IllegalStateException(
                "app.unsubscribe.secret must be set when app.phone.management.enabled=true — " +
                    "the phone-revert HMAC token is signed with this key. Configure UNSUBSCRIBE_SECRET " +
                    "(min 32 bytes) before flipping the phone-management flag.",
            )
        }
        // SmsSender is the only delivery channel for phone-management OTP + alerts.
        // PhoneCodeDeliveryService (with TG-Gateway routing) is deliberately NOT
        // used here: proving SIM possession is the entire point of phone-OTP, and
        // a TG-Gateway-delivered code arrives via the user's existing TG account
        // rather than the new SIM. With management.enabled=true the bean must be
        // wired (prod/staging already enforce this via SmsSenderStartupValidator
        // for the login flag — the management flag should not run without it).
        if (managementProperties.enabled && smsSender == null) {
            log.warn(
                "PhoneManagementService: SmsSender bean is NOT wired — " +
                    "OTP and revert-alert SMS will fail at send. Configure SMS_SENDER_PROVIDER " +
                    "or disable app.phone.management.enabled.",
            )
        }
        // Surface a missing SuspiciousActivitySignals wire at
        // boot rather than as a silent production miss. The detectors are
        // side-effect-only (audit + counter, never block), so an absent
        // bean would not break the happy path, but it would mean ops never
        // sees the takeover-pattern signal.
        if (managementProperties.enabled && suspiciousActivitySignals == null) {
            log.warn(
                "PhoneManagementService: SuspiciousActivitySignals bean is NOT wired — " +
                    "phone-change-after-password and phone-change-after-device-change " +
                    "detectors are silently disabled.",
            )
        }
    }

    /**
     * Reuses [unsubscribeProperties.secret] for revert-token signing — both share
     * the same operational rotation lifecycle and per-purpose namespacing is
     * already enforced by the payload structure (canonical-shape collision with
     * email-revert is irrelevant because the DB lookup is per-table: a phone
     * token can only match a pending_phone_changes row, never a
     * pending_email_changes row).
     */
    private val revertTokenService = HmacTokenService(
        secret = unsubscribeProperties.secret,
        parser = PhoneRevertPayloadParser,
        clock = clock,
    )

    // ── add (first-time phone attach) ──────────────────────────────────────────

    fun requestAdd(user: User, rawPhone: String) {
        rejectIfStaff(user)
        doRequestAdd(user, rawPhone)
    }

    private fun doRequestAdd(user: User, rawPhone: String) = instrument("add_request") {
        val phone = PhoneNormalizer.normalize(rawPhone)

        if (findVerifiedPhone(user.id!!) != null) {
            throw BusinessRuleException(
                "Телефон уже привязан — используйте смену номера",
                ErrorCode.PHONE_ALREADY_VERIFIED,
            )
        }
        if (isPhoneTakenByAnotherUser(phone, excludingUserId = user.id!!)) {
            throw BusinessRuleException(
                "Этот номер уже используется другим аккаунтом",
                ErrorCode.PHONE_ALREADY_TAKEN,
            )
        }

        val issue = otpCodeService.generate(phone, OtpType.PHONE_ADD)
        sendOtpSms(phone, issue.code)

        auditService.log(
            action = "PHONE_ADD_REQUESTED",
            actorId = user.id,
            entityType = "PHONE",
            entityId = maskPhone(phone),
        )
    }

    fun verifyAdd(user: User, rawPhone: String, code: String) {
        rejectIfStaff(user)
        doVerifyAdd(user, rawPhone, code)
    }

    private fun doVerifyAdd(user: User, rawPhone: String, code: String) = instrument("add_verify") {
        val phone = PhoneNormalizer.normalize(rawPhone)

        if (findVerifiedPhone(user.id!!) != null) {
            throw BusinessRuleException("Телефон уже привязан", ErrorCode.PHONE_ALREADY_VERIFIED)
        }
        if (!otpCodeService.verify(phone, OtpType.PHONE_ADD, code)) {
            throw BusinessRuleException("Неверный код", ErrorCode.OTP_MAX_ATTEMPTS)
        }
        // Re-check uniqueness AFTER OTP verify (window between request + verify).
        if (isPhoneTakenByAnotherUser(phone, excludingUserId = user.id!!)) {
            throw BusinessRuleException(
                "Этот номер уже используется другим аккаунтом",
                ErrorCode.PHONE_ALREADY_TAKEN,
            )
        }

        try {
            userAuthIdentityRepository.save(
                UserAuthIdentity(
                    user = user,
                    provider = AuthProvider.PHONE,
                    providerUserId = phone,
                    verified = true,
                    accountContext = user.accountContext,
                ),
            )
        } catch (e: DataIntegrityViolationException) {
            // Race with parallel verify (uq_identity_provider_userid_context).
            throw BusinessRuleException(
                "Этот номер уже используется другим аккаунтом",
                ErrorCode.PHONE_ALREADY_TAKEN,
            )
        }

        auditService.log(
            action = "PHONE_ADDED",
            actorId = user.id,
            entityType = "PHONE",
            entityId = maskPhone(phone),
        )
    }

    // ── change (swap existing verified phone) ──────────────────────────────────

    fun requestChange(user: User, rawNewPhone: String) {
        rejectIfStaff(user)
        doRequestChange(user, rawNewPhone)
    }

    private fun doRequestChange(user: User, rawNewPhone: String) = instrument("change_request") {
        val newPhone = PhoneNormalizer.normalize(rawNewPhone)
        val current = findVerifiedPhone(user.id!!)
            ?: throw BusinessRuleException(
                "У вас не привязан телефон — используйте флоу добавления, не смены",
                ErrorCode.PHONE_NO_VERIFIED_IDENTITY,
            )
        if (current.providerUserId == newPhone) {
            throw BusinessRuleException("Новый номер совпадает с текущим", ErrorCode.VALIDATION_ERROR)
        }
        if (isPhoneTakenByAnotherUser(newPhone, excludingUserId = user.id!!)) {
            throw BusinessRuleException(
                "Этот номер уже используется другим аккаунтом",
                ErrorCode.PHONE_ALREADY_TAKEN,
            )
        }

        // Check ACTIVE PENDING first, COOLDOWN second.
        // `findLatestByUserId` returns the active row too if one exists, so
        // doing cooldown first surfaces "повторите после X" when the actual
        // condition is "у вас уже идёт смена" — the user can complete that
        // one instead of waiting 48h. Active-pending is the more specific
        // and actionable error, so it goes first.
        // Active-pending check carries a `details.hasActive=true` hint so
        // the FE can switch from a generic error toast to "refetch the
        // pending lookup → show the cancel banner" path without parsing
        // free-text. Stage-3-tail closure.
        if (pendingChangeRepository.findActiveByUserId(user.id!!, clock.instant()) != null) {
            throw BusinessRuleException(
                "Активная смена номера уже идёт — завершите или отмените её",
                ErrorCode.PHONE_CHANGE_PENDING,
                details = mapOf("hasActive" to "true"),
            )
        }
        // Cooldown — 48h since last change ATTEMPT (any state, terminal or in-flight).
        // Mirrors email-change rationale: rate-limits attempts, not just completions,
        // so an attacker with a stolen session cannot rapid-init multiple changes
        // hoping one bypasses alerts. After the active-pending check above, the
        // "recent" row here is always a TERMINAL one (finalized/reverted/revoked).
        val cooldown = Duration.ofHours(managementProperties.changeCooldownHours)
        val recent = pendingChangeRepository
            .findLatestByUserId(user.id!!, PageRequest.of(0, 1))
            .firstOrNull()
        if (recent != null) {
            val unlockAt = recent.createdAt.plus(cooldown)
            if (unlockAt.isAfter(clock.instant())) {
                // `details.unlockAt` is an ISO-8601 instant so the FE can
                // render a relative-time copy ("повторить через 2 дня")
                // without parsing the free-text message. Stage-3-tail.
                throw BusinessRuleException(
                    "Слишком частая смена номера — повторите после $unlockAt",
                    ErrorCode.PHONE_CHANGE_COOLDOWN,
                    details = mapOf("unlockAt" to unlockAt.toString()),
                )
            }
        }

        // Suspicious-pattern detectors mirror the email surface:
        // "credential change → contact swap" is the classic account-takeover
        // signature (attacker steals creds → sets new password to extend
        // session lifetime → changes recovery contact to lock victim out).
        // Phone is high-impact because once `PHONE_AUTH_ENABLED=true`, the
        // attached SIM grants standalone sign-in.
        //
        // Ordering: detectors are CALLED before `otpCodeService.generate`
        // so the audit-event publish + counter fire AT OR BEFORE the OTP
        // ships. Caveat: `auditService.log` dispatches via the bounded
        // `auditExecutor` (4/8/1000 CALLER_RUNS) — under saturation the
        // audit row commit may settle AFTER the SMS lands. Under normal
        // load the executor polls within microseconds so audit always
        // wins. The counter increment is fully synchronous.
        //
        // Side-effects only — calling flow proceeds regardless. The signal
        // is high-fidelity-but-not-unambiguous (a panicked self-recovery
        // produces the same sequence), so auto-blocking would degrade UX
        // for legitimate users without proportionate security gain.
        detectSuspiciousPhoneAfterPasswordChange(user, current.providerUserId, newPhone)
        detectSuspiciousPhoneAfterDeviceChange(user, current.providerUserId, newPhone)

        // OTP to the NEW number — proves SIM possession before swap.
        val issue = otpCodeService.generate(newPhone, OtpType.PHONE_CHANGE)
        sendOtpSms(newPhone, issue.code)

        auditService.log(
            action = "PHONE_CHANGE_REQUESTED",
            actorId = user.id,
            entityType = "PHONE",
            entityId = maskPhone(current.providerUserId) + " → " + maskPhone(newPhone),
        )
    }

    /**
     * §9.3 row 1 (phone variant) — fires when [requestChange] is called
     * within [SUSPICIOUS_PHONE_AFTER_PASSWORD_WINDOW] of a successful
     * password set. Side effects only (audit + counter); calling flow
     * proceeds. `user.passwordChangedAt` may be null for accounts created
     * before the tracking column existed or for accounts that never had a
     * password — both skipped silently.
     */
    private fun detectSuspiciousPhoneAfterPasswordChange(user: User, oldPhone: String, newPhone: String) {
        val passwordChangedAt = user.passwordChangedAt
        if (passwordChangedAt == null) {
            log.debug("suspicious-pattern detector: passwordChangedAt null for userId={}, skipping", user.id)
            return
        }
        val sincePasswordChange = Duration.between(passwordChangedAt, clock.instant())
        if (sincePasswordChange.isNegative || sincePasswordChange > SUSPICIOUS_PHONE_AFTER_PASSWORD_WINDOW) {
            return
        }
        auditService.log(
            action = "SUSPICIOUS_PHONE_CHANGE_AFTER_PASSWORD",
            actorId = user.id,
            entityType = "PHONE",
            entityId = maskPhone(oldPhone) + " → " + maskPhone(newPhone),
            metadata = """{"millisSincePasswordChange":${sincePasswordChange.toMillis()}}""",
        )
        meterRegistry?.counter(
            "phone.suspicious_pattern",
            "pattern", "phone_change_after_password",
        )?.increment()
    }

    /**
     * §9.3 row 2 (phone variant) — fires when [requestChange] runs within
     * [SUSPICIOUS_PHONE_AFTER_DEVICE_CHANGE_WINDOW] of a successful new-device
     * login. The sequence "new device → change phone" is the same
     * account-takeover signature as the password→phone variant just above,
     * from a different starting move. Side effects only.
     *
     * Signal source: Redis marker set by
     * [com.qleex.notifications.email.NewDeviceLoginNotifier.notifyIfFirstLogin]
     * via [SuspiciousActivitySignals.markNewDeviceLogin]. Marker absence
     * means "no recent device change OR signals service unavailable" —
     * either way the detector skips silently (fail-open posture).
     */
    private fun detectSuspiciousPhoneAfterDeviceChange(user: User, oldPhone: String, newPhone: String) {
        val userId = user.id ?: return
        val signals = suspiciousActivitySignals ?: return
        val lastDeviceChange = signals.lastNewDeviceLoginAt(userId) ?: return
        val sinceDeviceChange = Duration.between(lastDeviceChange, clock.instant())
        if (sinceDeviceChange.isNegative || sinceDeviceChange > SUSPICIOUS_PHONE_AFTER_DEVICE_CHANGE_WINDOW) {
            return
        }
        auditService.log(
            action = "SUSPICIOUS_PHONE_CHANGE_AFTER_DEVICE_CHANGE",
            actorId = userId,
            entityType = "PHONE",
            entityId = maskPhone(oldPhone) + " → " + maskPhone(newPhone),
            metadata = """{"millisSinceDeviceChange":${sinceDeviceChange.toMillis()}}""",
        )
        meterRegistry?.counter(
            "phone.suspicious_pattern",
            "pattern", "phone_change_after_device_change",
        )?.increment()
    }

    /**
     * Verify OTP, swap identity, persist pending_phone_changes row anchoring
     * the 24h revert window to the alert-sent time. Caller (controller) is
     * responsible for sending the alert SMS to OLD with the returned token.
     *
     * SERIALIZABLE isolation prevents two parallel confirm calls from racing
     * on the identity swap. Concretely: Postgres SSI (Serializable Snapshot
     * Isolation) places PREDICATE LOCKS on the `findVerifiedPhone` read —
     * NOT row-locks — and a conflicting concurrent transaction aborts at
     * commit-validation with SQLState 40001
     * (`CannotSerializeTransactionException`).
     * `GlobalExceptionHandler.handleSerializationConflict` maps this to HTTP
     * 409 with `ErrorCode.CONCURRENT_MODIFICATION` (shared envelope across
     * email + phone surfaces; same "retry" semantics). We do NOT auto-retry
     * server-side because the operation is user-intent (clicking "confirm")
     * — silent retry could double-apply if the original commit landed too.
     */
    // @Transactional stays on the outer method so Spring's proxy actually
    // wraps the call. The staff guard runs first (cheap, no DB) inside the
    // tx — Spring opens a tx, the guard throws BusinessRuleException, the
    // tx rolls back with no DB I/O. The actual instrumented body is then
    // invoked DIRECTLY (no proxy), but it runs inside the same tx because
    // the proxy boundary is at `confirmChange`.
    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun confirmChange(user: User, rawNewPhone: String, code: String): ChangeOutcome {
        rejectIfStaff(user)
        return instrumentedConfirmChange(user, rawNewPhone, code)
    }

    private fun instrumentedConfirmChange(user: User, rawNewPhone: String, code: String): ChangeOutcome = instrument("change_confirm") {
        val newPhone = PhoneNormalizer.normalize(rawNewPhone)
        val identity = findVerifiedPhone(user.id!!)
            ?: throw BusinessRuleException(
                "У вас не привязан телефон",
                ErrorCode.PHONE_NO_VERIFIED_IDENTITY,
            )
        val oldPhone = identity.providerUserId

        if (!otpCodeService.verify(newPhone, OtpType.PHONE_CHANGE, code)) {
            throw BusinessRuleException("Неверный код", ErrorCode.OTP_MAX_ATTEMPTS)
        }
        if (isPhoneTakenByAnotherUser(newPhone, excludingUserId = user.id!!)) {
            throw BusinessRuleException(
                "Этот номер уже используется другим аккаунтом",
                ErrorCode.PHONE_ALREADY_TAKEN,
            )
        }

        // Build revert payload + token before any DB mutation so we can store
        // the hash in the pending row in one transaction step.
        val pendingId = UUID.randomUUID()
        val now = clock.instant()
        val revertExpiresAt = now.plus(Duration.ofHours(managementProperties.revertWindowHours))
        val nonce = randomNonce()
        val payload = PhoneRevertPayload(pendingId, revertExpiresAt, nonce)
        val tokenString = revertTokenService.issue(payload)
        val tokenHash = sha256(tokenString)

        identity.providerUserId = newPhone
        try {
            userAuthIdentityRepository.save(identity)

            pendingChangeRepository.save(
                PendingPhoneChange(
                    user = user,
                    oldPhone = oldPhone,
                    newPhone = newPhone,
                    revertTokenHash = tokenHash,
                    oldPhoneAlertSentAt = now,
                    revertExpiresAt = revertExpiresAt,
                    // Explicit clock-pass (Stage 3 review): avoids the
                    // PendingPhoneChange constructor's `Instant.now()` default
                    // which would skew from this transaction's `now` by a
                    // few nanoseconds and break fixed-clock test assertions.
                    createdAt = now,
                    id = pendingId,
                ),
            )
        } catch (e: DataIntegrityViolationException) {
            // Either uq_identity_provider_userid_context (another user claimed the
            // number) or uq_pending_phone_changes_new_phone_active (another user
            // mid-change targets it).
            throw BusinessRuleException(
                "Этот номер уже используется другим аккаунтом",
                ErrorCode.PHONE_ALREADY_TAKEN,
            )
        }

        auditService.log(
            action = "PHONE_CHANGED",
            actorId = user.id,
            entityType = "PHONE",
            entityId = maskPhone(oldPhone) + " → " + maskPhone(newPhone),
        )

        // Drop `return` keyword: lambda's last expression IS the returned value.
        // Non-local `return` from an inline lambda would skip instrument()'s
        // recordAction("success") line. Same as EmailManagementService.confirmChange.
        ChangeOutcome(
            oldPhone = oldPhone,
            newPhone = newPhone,
            revertToken = tokenString,
            revertExpiresAt = revertExpiresAt,
            userLocale = user.preferredLanguage,
        )
    }

    // ── revert ─────────────────────────────────────────────────────────────────

    /**
     * Verify a presented token (HMAC + DB lookup, NO consume). Used by GET
     * /p/revert?t=... to render the confirm page.
     *
     * Intentionally NOT audited — the GET endpoint is hit by
     * SMS-link-preview scanners (some carrier MMSCs, spam filters) before
     * any user click, so auditing every lookup would flood the audit chain
     * with noise and obscure the meaningful POST/executeRevert audits. The
     * per-branch counter (`revert_lookup/success|rejected|tampered`) gives
     * ops the signal they need without the chain pollution.
     */
    fun lookupRevert(token: String): RevertLookup {
        val outcome = when (val r = revertTokenService.verify(token)) {
            is HmacTokenVerifyResult.Valid -> {
                val tokenHash = sha256(token)
                val pending = pendingChangeRepository.findActiveRevertable(tokenHash, clock.instant())
                if (pending == null) {
                    RevertLookup.Expired // either already consumed or window passed
                } else {
                    RevertLookup.Renderable(maskPhone(pending.newPhone))
                }
            }
            HmacTokenVerifyResult.Expired -> RevertLookup.Expired
            HmacTokenVerifyResult.Tampered, HmacTokenVerifyResult.Malformed -> RevertLookup.Invalid
        }
        recordAction(
            "revert_lookup",
            when (outcome) {
                is RevertLookup.Renderable -> "success"
                RevertLookup.Expired -> "rejected"
                RevertLookup.Invalid -> "tampered"
            },
        )
        return outcome
    }

    /**
     * Atomically consume the revert token + roll back identity. Single-use
     * guaranteed by the UPDATE-RETURNING in
     * [PendingPhoneChangeRepository.consumeRevertAtomic].
     */
    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun executeRevert(token: String): RevertOutcome {
        val outcome = doExecuteRevert(token)
        recordAction(
            "revert_execute",
            when (outcome) {
                is RevertOutcome.Reverted -> "success"
                RevertOutcome.Expired -> "rejected"
                RevertOutcome.Invalid -> "tampered"
            },
        )
        return outcome
    }

    private fun doExecuteRevert(token: String): RevertOutcome {
        // Exhaustive `when` — sealed-interface drift fails compile rather than
        // silently mapping to Invalid via an `else` arm.
        val verifyResult = revertTokenService.verify(token)
        when (verifyResult) {
            is HmacTokenVerifyResult.Valid -> { /* fall through to consume */ }
            HmacTokenVerifyResult.Expired -> return RevertOutcome.Expired
            HmacTokenVerifyResult.Tampered, HmacTokenVerifyResult.Malformed -> return RevertOutcome.Invalid
        }
        val tokenHash = sha256(token)

        val pending = pendingChangeRepository.findActiveRevertable(tokenHash, clock.instant())
            ?: return RevertOutcome.Expired

        val updated = pendingChangeRepository.consumeRevertAtomic(tokenHash, clock.instant())
        if (updated == 0) return RevertOutcome.Expired // race: someone else just consumed it

        // Roll back identity — same row, original providerUserId.
        val identity = findVerifiedPhone(pending.user.id!!)
            ?: throw IllegalStateException("PHONE identity vanished mid-revert for user ${pending.user.id}")
        // Defence-in-depth: with cooldown (48h) > revert window (24h)
        // a sequential A→B→C scenario where C is current and we try to roll
        // back B→A should be impossible. But if those properties ever drift,
        // OR an admin tool bypasses cooldown, OR clock-skew opens a window,
        // we must NOT silently overwrite C with A — that would discard the
        // user's deliberate second change. The token is already consumed
        // (consumeRevertAtomic returned 1), so surface as Expired without
        // mutating. The user's revert SMS is harmlessly stale.
        if (identity.providerUserId != pending.newPhone) {
            log.warn(
                "executeRevert: identity drift detected for userId={} — expected providerUserId={}, found={}. " +
                    "Token consumed without rollback to avoid overwriting subsequent change.",
                pending.user.id, maskPhone(pending.newPhone), maskPhone(identity.providerUserId),
            )
            meterRegistry?.counter("phone.management.revert.identity_drift")?.increment()
            return RevertOutcome.Expired
        }
        identity.providerUserId = pending.oldPhone
        userAuthIdentityRepository.save(identity)

        auditService.log(
            action = "PHONE_CHANGE_REVERTED",
            actorId = pending.user.id,
            entityType = "PHONE",
            entityId = maskPhone(pending.newPhone) + " → " + maskPhone(pending.oldPhone),
        )

        return RevertOutcome.Reverted(
            oldPhone = pending.oldPhone,
            newPhone = pending.newPhone,
            userLocale = pending.user.preferredLanguage,
        )
    }

    // ── authenticated UI cancel (Stage-3 doudely "доделать" — closes the
    //    "lost the SMS, gimme a way out of the 24h window" UX gap) ─────────────

    /**
     * Read-only lookup of the user's active pending phone change. Returns
     * null when none. Authenticated; no step-up (read).
     *
     * `@Transactional(readOnly=true)` keeps the Hibernate session open for
     * the duration of the call. The entity's `@ManyToOne(fetch = LAZY)`
     * on `user` doesn't trigger a second query here because the controller
     * only reads entity-level columns (`oldPhone`, `newPhone`, `createdAt`,
     * `revertExpiresAt`) — `pending.user` is never dereferenced.
     */
    @Transactional(readOnly = true)
    fun getActiveChange(user: User): PendingPhoneChange? {
        rejectIfStaff(user) // Stage-3-tail review MEDIUM — restore class-level invariant.
        return pendingChangeRepository.findActiveByUserId(user.id!!, clock.instant())
    }

    /**
     * Cancel the user's active pending change from the authenticated UI.
     * Same swap-back effect as [executeRevert] (SMS-link path) but with
     * distinct audit + counter so SOC can distinguish voluntary from
     * involuntary cancellations.
     *
     * Idempotent: no active row → [CancelOutcome.NoActive].
     * Race-safe: atomic UPDATE returning 0 → NoActive.
     * Drift-safe: if the PHONE identity providerUserId is no longer the
     * row's `new_phone`, do not overwrite the user's subsequent change —
     * mark the pending row revoked and return [CancelOutcome.CancelledWithIdentityDrift].
     */
    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun cancelActiveChange(user: User): CancelOutcome {
        rejectIfStaff(user)
        // Stage-3-tail review MEDIUM — explicit try/catch so an unexpected
        // throw (e.g. the IllegalStateException for vanished identity) is
        // observable via `change_cancel{result=error}` rather than silently
        // becoming a 500 with no metric. Mirrors instrument() shape used by
        // the request-* paths; kept inline rather than wrapping in
        // instrument {} because the sealed outcome maps result-tag values
        // (success/noop) that instrument() doesn't know about.
        val outcome = try {
            doCancelActiveChange(user)
        } catch (e: Exception) {
            recordAction("change_cancel", "error")
            throw e
        }
        // NoActive is the idempotent no-op (UI POST after the user already
        // cancelled in another tab or via SMS link), NOT a user-input
        // rejection. "rejected" would inflate the alarm signal on the
        // normal idempotent path.
        recordAction(
            "change_cancel",
            when (outcome) {
                is CancelOutcome.Cancelled, is CancelOutcome.CancelledWithIdentityDrift -> "success"
                CancelOutcome.NoActive -> "noop"
            },
        )
        return outcome
    }

    private fun doCancelActiveChange(user: User): CancelOutcome {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val now = clock.instant()
        val pending = pendingChangeRepository.findActiveByUserId(userId, now)
            ?: return CancelOutcome.NoActive

        // Atomic terminal-state transition (matches consumeRevertAtomic shape).
        // The same `revertExpiresAt > :now` predicate as findActiveByUserId
        // closes the post-expiry-pre-cleanup zombie window — a row whose
        // 24h window already passed but the daily cleanup scheduler hasn't
        // yet finalized it would otherwise be swap-back-able for up to 28h
        // (review HIGH closure).
        val updated = pendingChangeRepository.cancelActiveByUserId(userId, now)
        if (updated == 0) {
            // Lost a race to the SMS-link revert or the cleanup scheduler.
            // Caller treats as already-cancelled (no-op success on UI).
            return CancelOutcome.NoActive
        }

        // Swap identity back — same defence as executeRevert.
        val identity = findVerifiedPhone(userId)
            ?: throw IllegalStateException("PHONE identity vanished mid-cancel for user $userId")
        if (identity.providerUserId != pending.newPhone) {
            log.warn(
                "cancelActiveChange: identity drift detected for userId={} — expected providerUserId={}, found={}. " +
                    "Pending row marked revoked, identity left untouched to preserve subsequent change.",
                userId, maskPhone(pending.newPhone), maskPhone(identity.providerUserId),
            )
            meterRegistry?.counter("phone.management.cancel.identity_drift")?.increment()
            // Stage-3-tail review MEDIUM — entityId reflects the actual state
            // (no swap happened) instead of misleadingly showing newPhone→oldPhone.
            auditService.log(
                action = "PHONE_CHANGE_REVOKED_BY_USER",
                actorId = userId,
                entityType = "PHONE",
                entityId = maskPhone(pending.newPhone) + " (drift — not swapped)",
                metadata = """{"identityDrift":true,"observedProviderUserId":"${maskPhone(identity.providerUserId)}"}""",
            )
            return CancelOutcome.CancelledWithIdentityDrift(pending.oldPhone, pending.newPhone)
        }
        identity.providerUserId = pending.oldPhone
        userAuthIdentityRepository.save(identity)

        auditService.log(
            action = "PHONE_CHANGE_REVOKED_BY_USER",
            actorId = userId,
            entityType = "PHONE",
            entityId = maskPhone(pending.newPhone) + " → " + maskPhone(pending.oldPhone),
        )
        return CancelOutcome.Cancelled(pending.oldPhone, pending.newPhone)
    }

    // ── observability helpers ──────────────────────────────────────────────────

    /**
     * Same shape as EmailManagementService.instrument — see that KDoc for the
     * SERIALIZABLE commit-failure caveat (counter records `success` before the
     * tx commit; rare 40001 conflicts over-count success by 1).
     *
     * Staff rejection is handled in the public-method wrapper BEFORE instrument
     * fires (Stage 3 review H1 refactor). The dedicated
     * `phone.management.staff_blocked` counter is the authoritative signal for
     * staff probes; the per-action `result=rejected` counter is reserved for
     * user-input rejections (already-attached, taken, cooldown).
     */
    private inline fun <T> instrument(action: String, block: () -> T): T {
        return try {
            val r = block()
            recordAction(action, "success")
            r
        } catch (e: BusinessRuleException) {
            recordAction(action, "rejected")
            throw e
        } catch (e: Exception) {
            recordAction(action, "error")
            throw e
        }
    }

    private fun recordAction(action: String, result: String) {
        meterRegistry?.counter("phone.management.action", "action", action, "result", result)?.increment()
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private fun rejectIfStaff(user: User) {
        if (user.role.isStaff) {
            auditService.log(
                action = "STAFF_PHONE_MANAGEMENT_BLOCKED",
                actorId = user.id,
                entityType = "PHONE",
                metadata = """{"role":"${user.role.name}"}""",
            )
            meterRegistry?.counter("phone.management.staff_blocked", "role", user.role.name)?.increment()
            // Same envelope shape as PhoneAuthFeatureFlag — staff sees a generic
            // "disabled" 403 with no enumeration of why.
            throw BusinessRuleException(
                "Phone management disabled for this account",
                ErrorCode.PHONE_MANAGEMENT_DISABLED,
            )
        }
    }

    private fun findVerifiedPhone(userId: UUID): UserAuthIdentity? =
        userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(
            userId = userId,
            provider = AuthProvider.PHONE,
        )

    private fun isPhoneTakenByAnotherUser(phone: String, excludingUserId: UUID): Boolean {
        val identity = userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.PHONE, phone)
        return identity != null && identity.user.id != excludingUserId && identity.verified
    }

    private fun sendOtpSms(phone: String, code: String) {
        val sender = smsSender
            ?: throw IllegalStateException(
                "SmsSender not wired but phone-management OTP requested — " +
                    "this should have been caught at boot. Check SmsSenderStartupValidator config.",
            )
        // Format consistent with PhoneCodeDeliveryService.sendViaSms — same wording
        // so RU SMS-aggregator templates (sender-name-binding, anti-spam keyword
        // allowlist) match either origin without separate registration.
        sender.sendSms(phone, "Qleex: код $code")
    }

    private fun randomNonce(): String {
        val b = ByteArray(NONCE_LENGTH_BYTES)
        rng.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    // ThreadLocal-cached MessageDigest avoids the JCA Provider-registry lock
    // on every confirmChange / executeRevert. Same pattern as EmailManagementService.
    private val sha256Cache: ThreadLocal<MessageDigest> =
        ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    private fun sha256(s: String): String {
        val digest = sha256Cache.get().digest(s.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /** Delegate to [PhoneIdentifierMasker] — kept as service-level alias so
     *  call sites that grew up around `service.maskPhone(...)` (controller,
     *  tests) don't all need to be rewritten. The actual implementation
     *  lives in the pure util. */
    internal fun maskPhone(phone: String): String = PhoneIdentifierMasker.mask(phone)

    private companion object {
        const val NONCE_LENGTH_BYTES = 12

        // Matches plan §9.3 row 1 (5 min) and email surface.
        // Short enough that the attacker's "set password → change phone"
        // sequence falls inside it; long enough that a legitimate
        // self-recovery flow (user notices breach, changes password, then
        // updates phone on the same screen session) also falls inside it.
        // The detector emits for both; ops triages from the audit metadata.
        val SUSPICIOUS_PHONE_AFTER_PASSWORD_WINDOW: Duration = Duration.ofMinutes(5)

        // Matches plan §9.3 row 2 (10 min) and email surface.
        // Wider than the password window because a user who legitimately
        // sets up a new device has more reason to update their phone
        // shortly after (account-recovery clean-up, contact-change
        // alongside device-change). Wider = more false positives accepted
        // in exchange for catching slower attacks where the adversary
        // takes longer to pivot from device-takeover to contact-takeover.
        val SUSPICIOUS_PHONE_AFTER_DEVICE_CHANGE_WINDOW: Duration = Duration.ofMinutes(10)
    }

    // ── outcome types — caller (controller) uses these to drive SMS sends ──

    data class ChangeOutcome(
        val oldPhone: String,
        val newPhone: String,
        val revertToken: String,
        val revertExpiresAt: Instant,
        val userLocale: Language,
    )

    sealed interface RevertLookup {
        data class Renderable(val maskedNewPhone: String) : RevertLookup
        /** Token cryptographically valid but window passed or already consumed. */
        data object Expired : RevertLookup
        /** Token tampered or malformed. */
        data object Invalid : RevertLookup
    }

    sealed interface RevertOutcome {
        data class Reverted(val oldPhone: String, val newPhone: String, val userLocale: Language) : RevertOutcome
        data object Expired : RevertOutcome
        data object Invalid : RevertOutcome
    }

    /**
     * Outcome of authenticated UI cancel (`DELETE /me/phone/change`).
     * Distinct from [RevertOutcome] because the trigger context differs
     * (auth token vs SMS-link) and the audit trail records the
     * provenance separately (PHONE_CHANGE_REVOKED_BY_USER vs
     * PHONE_CHANGE_REVERTED).
     */
    sealed interface CancelOutcome {
        /** Active row was found and revoked; identity swapped back to the old phone. */
        data class Cancelled(val oldPhone: String, val newPhone: String) : CancelOutcome
        /** No active pending row for this user — idempotent no-op. */
        data object NoActive : CancelOutcome
        /**
         * Active row was revoked, but the identity providerUserId has since
         * drifted (e.g. an admin tool wrote a third value). The pending row
         * is marked revoked but identity is NOT mutated. Operator-visible
         * via `phone.management.cancel.identity_drift` counter.
         */
        data class CancelledWithIdentityDrift(val oldPhone: String, val newPhone: String) : CancelOutcome
    }
}
