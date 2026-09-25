package com.qleex.notifications.email

import com.qleex.audit.AuditService
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.auth.otp.issueAndDeliver
import com.qleex.auth.otp.requireSentIfRetryable
import com.qleex.auth.sender.EmailNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.common.security.HmacTokenService
import com.qleex.common.security.HmacTokenVerifyResult
import com.qleex.notifications.transport.LifecycleEmailService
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
 * Implements email add / change / revert per `docs/plans/email-system.md` §1.
 *
 * 5 operations, all gated by [EmailManagementProperties.enabled] at the controller
 * (this service can be called only when the master flag is on):
 *
 *  - [requestAdd]            — phone-OTP user attaches a fresh email. OTP issued via
 *                              [OtpCodeService] (type=EMAIL_ADD), delivered via
 *                              [LifecycleEmailService.sendEmailAddVerify].
 *  - [verifyAdd]             — submit OTP, create UserAuthIdentity(EMAIL, verified).
 *                              Rejects if email already verified by another user.
 *  - [requestChange]         — start replacement of existing verified email. Sends
 *                              OTP to NEW + alert with revert link to OLD. Rate-limited
 *                              (cooldown 48h since last successful change).
 *  - [confirmChange]         — submit OTP, swap UserAuthIdentity.providerUserId,
 *                              create pending_email_changes row with revert window.
 *                              Atomic SERIALIZABLE transaction; row-lock on identity
 *                              prevents two parallel confirms from interleaving.
 *  - [executeRevert]         — consume revert token atomically (single-use UPDATE-
 *                              RETURNING in [PendingEmailChangeRepository]),
 *                              rollback the identity. Sends [LifecycleEmailService.
 *                              sendEmailReverted] to BOTH addresses.
 *
 * Re-auth gating happens at the controller via [com.qleex.auth.ReAuthService].
 *
 * Suppression-list checks happen at the controller via [EmailDeliveryService] before
 * any send is attempted; this service does not need to re-check.
 */
@Service
class EmailManagementService(
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val pendingChangeRepository: PendingEmailChangeRepository,
    private val otpCodeService: OtpCodeService,
    private val lifecycleEmailService: LifecycleEmailService,
    private val auditService: AuditService,
    private val managementProperties: EmailManagementProperties,
    private val unsubscribeProperties: UnsubscribeProperties,
    private val emailVerificationGuard: EmailVerificationGuard,
    private val clock: Clock = Clock.systemUTC(),
    // PR-11 — defaulted-last so existing positional test fixtures (which
    // terminate at clock) compile unchanged. Tags `action` ∈ {add_request,
    // add_verify, change_request, change_confirm, revert_lookup,
    // revert_execute} × `result` ∈ {success, rejected, tampered, error}.
    // 6×4 = 24 series — bounded cardinality. `tampered` distinguishes
    // HMAC-forged / malformed revert tokens from legitimate stale clicks
    // (Expired) so an attacker probing the surface is visible separately
    // from normal user friction. Specific ErrorCode lives in the audit log
    // + thrown exception details, NOT in the metric tag.
    private val meterRegistry: MeterRegistry? = null,
    // PR-36 §9.3 row 2 — read by detectSuspiciousEmailAfterDeviceChange.
    // Nullable + defaulted-last so existing positional test fixtures
    // (those that terminate before this parameter) still compile.
    // Production wires the bean.
    private val suspiciousActivitySignals: SuspiciousActivitySignals? = null,
) {
    private val log = LoggerFactory.getLogger(EmailManagementService::class.java)
    private val rng = SecureRandom()

    init {
        // Defence-in-depth — refuse to start the email-management surface when its
        // signing secret is empty. Scope the check to `enabled=true` so dev/test
        // profiles (where UNSUBSCRIBE_SECRET is typically unset) keep loading the
        // bean without crashing — the surface is off there anyway. In prod with
        // the flag on but secret missing we fail fast at startup; mistake-stops at
        // SecretKeySpec("Empty key") on first HMAC call would be opaque.
        if (managementProperties.enabled && unsubscribeProperties.secret.isBlank()) {
            throw IllegalStateException(
                "app.unsubscribe.secret must be set when app.email.management.enabled=true — " +
                    "the email-revert HMAC token is signed with this key. Configure UNSUBSCRIBE_SECRET " +
                    "(min 32 bytes, e.g. via gen-secrets.sh) before flipping the email-management flag.",
            )
        }
        // PR-36 review MED-3 — surface a missing SuspiciousActivitySignals wire
        // at boot rather than as a silent production miss. The parameter is
        // nullable-defaulted only so legacy positional test fixtures keep
        // compiling; in any environment where management.enabled=true, the
        // detector is part of the security contract and the bean MUST be wired.
        if (managementProperties.enabled && suspiciousActivitySignals == null) {
            log.warn(
                "EmailManagementService: SuspiciousActivitySignals bean is NOT wired — " +
                    "§9.3 row 2 detector (email change after device change) is silently disabled.",
            )
        }
    }

    /**
     * Reuses [unsubscribeProperties.secret] for revert-token signing — both share
     * the same operational rotation lifecycle and the per-purpose namespacing is
     * already enforced by the canonical-payload structure (UnsubscribePayload's
     * 4-field shape vs EmailRevertPayload's 3-field shape) — a token from one
     * cannot parse as the other.
     */
    private val revertTokenService = HmacTokenService(
        secret = unsubscribeProperties.secret,
        parser = EmailRevertPayloadParser,
        clock = clock,
    )

    // ── add (first-time email attach) ──────────────────────────────────────────

    fun requestAdd(user: User, rawEmail: String) = instrument("add_request") {
        val email = EmailNormalizer.normalize(rawEmail)

        // User already has an email identity → use change flow instead.
        if (findVerifiedEmail(user.id!!) != null) {
            throw BusinessRuleException("Email уже привязан — используйте смену почты", ErrorCode.EMAIL_ALREADY_VERIFIED)
        }
        if (isEmailTakenByAnotherUser(email, excludingUserId = user.id!!)) {
            throw BusinessRuleException("Этот email уже используется другим аккаунтом", ErrorCode.EMAIL_ALREADY_TAKEN)
        }

        // OtpCodeService handles cooldown + per-(identifier × type) rate limit + storage.
        otpCodeService.issueAndDeliver(email, OtpType.EMAIL_ADD) { issue ->
            lifecycleEmailService.sendEmailAddVerify(
                to = email,
                locale = user.preferredLanguage.toLocale(),
                code = issue.code,
                // Аудит 2026-08-01: без аудитории сотруднику уходил клиентский шаблон.
                audience = com.qleex.auth.StaffAudience.fromRole(user.role),
            ).requireSentIfRetryable()
        }
        auditService.log(
            action = "EMAIL_ADD_REQUESTED",
            actorId = user.id,
            entityType = "EMAIL",
            entityId = maskEmail(email),
        )
    }

    fun verifyAdd(user: User, rawEmail: String, code: String) = instrument("add_verify") {
        val email = EmailNormalizer.normalize(rawEmail)

        if (findVerifiedEmail(user.id!!) != null) {
            throw BusinessRuleException("Email уже привязан", ErrorCode.EMAIL_ALREADY_VERIFIED)
        }
        if (!otpCodeService.verify(email, OtpType.EMAIL_ADD, code)) {
            throw BusinessRuleException("Неверный код", ErrorCode.OTP_MAX_ATTEMPTS)
        }
        // Re-check uniqueness AFTER OTP verify (window between request + verify).
        if (isEmailTakenByAnotherUser(email, excludingUserId = user.id!!)) {
            throw BusinessRuleException("Этот email уже используется другим аккаунтом", ErrorCode.EMAIL_ALREADY_TAKEN)
        }

        try {
            userAuthIdentityRepository.save(
                UserAuthIdentity(
                    user = user,
                    provider = AuthProvider.EMAIL,
                    providerUserId = email,
                    verified = true,
                    accountContext = user.accountContext,
                ),
            )
        } catch (e: DataIntegrityViolationException) {
            // Race with parallel verify (uq_identity_provider_userid_context).
            throw BusinessRuleException("Этот email уже используется другим аккаунтом", ErrorCode.EMAIL_ALREADY_TAKEN)
        }

        auditService.log(
            action = "EMAIL_ADDED",
            actorId = user.id,
            entityType = "EMAIL",
            entityId = maskEmail(email),
        )

        // Drop the booking-guard cache so the user can book in the same session
        // without waiting up to 60s for TTL expiry.
        emailVerificationGuard.invalidate(user.id!!)
    }

    // ── change (swap existing verified email) ──────────────────────────────────

    fun requestChange(user: User, rawNewEmail: String) = instrument("change_request") {
        val newEmail = EmailNormalizer.normalize(rawNewEmail)
        val current = findVerifiedEmail(user.id!!)
            ?: throw BusinessRuleException(
                "У вас не привязан email — используйте флоу добавления, не смены",
                ErrorCode.EMAIL_NO_VERIFIED_IDENTITY,
            )
        if (current.providerUserId == newEmail) {
            throw BusinessRuleException("Новый email совпадает с текущим", ErrorCode.VALIDATION_ERROR)
        }
        if (isEmailTakenByAnotherUser(newEmail, excludingUserId = user.id!!)) {
            throw BusinessRuleException("Этот email уже используется другим аккаунтом", ErrorCode.EMAIL_ALREADY_TAKEN)
        }

        // Cooldown — 48h since last change ATTEMPT (any state, terminal or in-flight).
        // Intentional: rate-limits change attempts, not just completions, so an attacker
        // who steals a session cannot rapid-init multiple changes hoping one bypasses
        // alerts. Abandoned (never confirmed) flows still consume the cooldown window;
        // the in-flight-active branch below covers the same case with a different code.
        val cooldown = Duration.ofHours(managementProperties.changeCooldownHours)
        val recent = pendingChangeRepository
            .findLatestByUserId(user.id!!, PageRequest.of(0, 1))
            .firstOrNull()
        if (recent != null) {
            val unlockAt = recent.createdAt.plus(cooldown)
            if (unlockAt.isAfter(clock.instant())) {
                throw BusinessRuleException(
                    "Слишком частая смена email — повторите после $unlockAt",
                    ErrorCode.EMAIL_CHANGE_COOLDOWN,
                )
            }
        }
        // Reject if there's already an active in-flight change.
        if (pendingChangeRepository.findActiveByUserId(user.id!!) != null) {
            throw BusinessRuleException(
                "Активная смена email уже идёт — завершите или отмените её",
                ErrorCode.EMAIL_CHANGE_PENDING,
            )
        }

        // PR-33 §9.3 row 1 — credential-stuffing → account-takeover signal.
        // Attacker steals creds, sets a new password (to bypass session expiry
        // protections), then immediately changes the contact email to lock the
        // victim out of recovery. Audit + alert WITHOUT auto-blocking — the
        // pattern is high-signal but not unambiguous (a panicked self-recovery
        // flow legitimately produces the same sequence). Ops triages from the
        // counter spike + audit row.
        //
        // CRITICAL ordering: detectors run BEFORE the OTP issue so the audit
        // row + metric land before any state mutates or message ships. Putting
        // a detector after `otpCodeService.generate` would mean the OTP is
        // already in the attacker-controlled inbox by the time ops sees the
        // signal (PR-33 review HIGH-1).
        detectSuspiciousEmailAfterPasswordChange(user, current.providerUserId, newEmail)
        detectSuspiciousEmailAfterDeviceChange(user, current.providerUserId, newEmail)

        // OTP to the NEW email — proves possession before swap.
        otpCodeService.issueAndDeliver(newEmail, OtpType.EMAIL_CHANGE) { issue ->
            lifecycleEmailService.sendEmailChangeOtp(
                to = newEmail,
                locale = user.preferredLanguage.toLocale(),
                code = issue.code,
                // Аудит 2026-08-01: без аудитории сотруднику уходил клиентский шаблон.
                audience = com.qleex.auth.StaffAudience.fromRole(user.role),
            ).requireSentIfRetryable()
        }

        auditService.log(
            action = "EMAIL_CHANGE_REQUESTED",
            actorId = user.id,
            entityType = "EMAIL",
            entityId = maskEmail(current.providerUserId) + " → " + maskEmail(newEmail),
        )
    }

    /**
     * §9.3 detector — fires when `requestChange` is called within
     * [SUSPICIOUS_EMAIL_AFTER_PASSWORD_WINDOW] of a successful password set.
     * Side effects only (audit + counter); the calling flow proceeds.
     * `user.passwordChangedAt` may be null for accounts created before the
     * tracking column was added (V1__init) or for accounts that have never
     * had a password set — we skip both cases (no signal to score). A
     * DEBUG-level log surfaces a third silent case: a code bug that omits
     * the `passwordChangedAt` write on a real password change, which would
     * otherwise make those accounts invisible to this detector.
     *
     * Transaction note: `requestChange` carries no `@Transactional` (only
     * `confirmChange` does). The audit row goes via Spring application-
     * event publishing with `fallbackExecution = true`, so it lands even
     * without an enclosing transaction. No rollback risk for the signal.
     */
    /**
     * §9.3 row 2 detector — fires when `requestChange` runs within
     * [SUSPICIOUS_EMAIL_AFTER_DEVICE_CHANGE_WINDOW] of a successful
     * new-device login. The sequence "new device → change email" is
     * the same account-takeover signature as PR-33's password→email
     * variant, just from a different starting move. Side effects only
     * (audit + counter); calling flow proceeds.
     *
     * Signal source: a Redis marker set by
     * [NewDeviceLoginNotifier.notifyIfFirstLogin] via
     * [SuspiciousActivitySignals.markNewDeviceLogin]. Marker absence
     * means "no recent device change OR signals service unavailable" —
     * either way the detector skips silently (fail-open posture).
     *
     * Transaction note: same as the password-change detector —
     * `requestChange` carries no `@Transactional`, the audit event
     * publishes with `fallbackExecution = true`, no rollback risk.
     */
    private fun detectSuspiciousEmailAfterDeviceChange(user: User, oldEmail: String, newEmail: String) {
        val userId = user.id ?: return
        val signals = suspiciousActivitySignals ?: return
        val lastDeviceChange = signals.lastNewDeviceLoginAt(userId) ?: return
        val sinceDeviceChange = Duration.between(lastDeviceChange, clock.instant())
        if (sinceDeviceChange.isNegative || sinceDeviceChange > SUSPICIOUS_EMAIL_AFTER_DEVICE_CHANGE_WINDOW) {
            return
        }
        auditService.log(
            action = "SUSPICIOUS_EMAIL_CHANGE_AFTER_DEVICE_CHANGE",
            actorId = userId,
            entityType = "EMAIL",
            entityId = maskEmail(oldEmail) + " → " + maskEmail(newEmail),
            metadata = """{"millisSinceDeviceChange":${sinceDeviceChange.toMillis()}}""",
        )
        meterRegistry?.counter(
            "email.suspicious_pattern",
            "pattern", "email_change_after_device_change",
        )?.increment()
    }

    private fun detectSuspiciousEmailAfterPasswordChange(user: User, oldEmail: String, newEmail: String) {
        val passwordChangedAt = user.passwordChangedAt
        if (passwordChangedAt == null) {
            log.debug("suspicious-pattern detector: passwordChangedAt null for userId={}, skipping", user.id)
            return
        }
        val sincePasswordChange = Duration.between(passwordChangedAt, clock.instant())
        if (sincePasswordChange.isNegative || sincePasswordChange > SUSPICIOUS_EMAIL_AFTER_PASSWORD_WINDOW) {
            return
        }
        // Use millis (not seconds) so sub-minute attack timings are visible
        // for session-replay forensics — 45 s after the password change is
        // a richer signal than zero.
        auditService.log(
            action = "SUSPICIOUS_EMAIL_CHANGE_AFTER_PASSWORD",
            actorId = user.id,
            entityType = "EMAIL",
            entityId = maskEmail(oldEmail) + " → " + maskEmail(newEmail),
            metadata = """{"millisSincePasswordChange":${sincePasswordChange.toMillis()}}""",
        )
        meterRegistry?.counter(
            "email.suspicious_pattern",
            "pattern", "email_change_after_password",
        )?.increment()
    }

    /**
     * Verify OTP, swap identity, send revert-link alert to OLD address, send
     * confirmation to NEW. Persists pending_email_changes row anchoring the
     * 24h revert window to the alert-sent time.
     *
     * SERIALIZABLE isolation prevents two parallel confirm calls from racing
     * on the identity swap — the second hits a serialization failure that
     * `GlobalExceptionHandler.handleSerializationConflict` maps to HTTP 409
     * with `ErrorCode.CONCURRENT_MODIFICATION` for client retry (Stage 4
     * renamed from email-specific to generic). We do NOT
     * auto-retry server-side because the operation is user-intent (clicking
     * "confirm") — silent retry could double-apply if the original commit
     * landed too.
     */
    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun confirmChange(user: User, rawNewEmail: String, code: String): ChangeOutcome = instrument("change_confirm") {
        val newEmail = EmailNormalizer.normalize(rawNewEmail)
        val identity = findVerifiedEmail(user.id!!)
            ?: throw BusinessRuleException(
                "У вас не привязан email",
                ErrorCode.EMAIL_NO_VERIFIED_IDENTITY,
            )
        val oldEmail = identity.providerUserId

        if (!otpCodeService.verify(newEmail, OtpType.EMAIL_CHANGE, code)) {
            throw BusinessRuleException("Неверный код", ErrorCode.OTP_MAX_ATTEMPTS)
        }
        if (isEmailTakenByAnotherUser(newEmail, excludingUserId = user.id!!)) {
            throw BusinessRuleException("Этот email уже используется другим аккаунтом", ErrorCode.EMAIL_ALREADY_TAKEN)
        }

        // Build the revert payload + token before any DB mutation so we can
        // store the hash in the pending row in one transaction step.
        val pendingId = UUID.randomUUID()
        val now = clock.instant()
        val revertExpiresAt = now.plus(Duration.ofHours(managementProperties.revertWindowHours))
        val nonce = randomNonce()
        val payload = EmailRevertPayload(pendingId, revertExpiresAt, nonce)
        val tokenString = revertTokenService.issue(payload)
        val tokenHash = sha256(tokenString)

        // Identity swap — same row, new providerUserId. Wrapped to translate the
        // unique-constraint race (another user just claimed this email between our
        // pre-OTP isEmailTakenByAnotherUser check and this save) into the correct
        // BusinessRuleException(EMAIL_ALREADY_TAKEN) → HTTP 409 instead of an opaque 500.
        identity.providerUserId = newEmail
        try {
            userAuthIdentityRepository.save(identity)

            // Pending row uses the pre-generated id so the token's pendingId matches.
            // old_email_alert_sent_at = now is correct: alert send happens immediately
            // after this transaction commits; if send fails the user can re-request
            // change but the existing row's window is already counting down.
            pendingChangeRepository.save(
                PendingEmailChange(
                    user = user,
                    oldEmail = oldEmail,
                    newEmail = newEmail,
                    revertTokenHash = tokenHash,
                    oldEmailAlertSentAt = now,
                    revertExpiresAt = revertExpiresAt,
                    createdAt = now,
                    id = pendingId,
                ),
            )
        } catch (e: DataIntegrityViolationException) {
            // Either uq_identity_provider_userid_context (another user claimed the email)
            // or uq_pending_email_changes_new_email_active (another user mid-change targets it).
            throw BusinessRuleException(
                "Этот email уже используется другим аккаунтом",
                ErrorCode.EMAIL_ALREADY_TAKEN,
            )
        }

        auditService.log(
            action = "EMAIL_CHANGED",
            actorId = user.id,
            entityType = "EMAIL",
            entityId = maskEmail(oldEmail) + " → " + maskEmail(newEmail),
        )

        // Drop the booking-guard cache so the user's next booking sees the new
        // address (the OLD address may now be on the suppression list — caller
        // gets the SUPPRESSED branch immediately rather than 60 s late).
        emailVerificationGuard.invalidate(user.id!!)

        // Drop the `return` keyword: the lambda's last expression IS the
        // returned value. A non-local `return` inside an inline lambda would
        // skip the instrument()'s post-block recordAction("success") line —
        // success counter would never increment for confirmChange. PR-11.
        ChangeOutcome(
            oldEmail = oldEmail,
            newEmail = newEmail,
            revertToken = tokenString,
            revertExpiresAt = revertExpiresAt,
            userLocale = user.preferredLanguage,
            userRole = user.role,
        )
    }

    // ── revert ─────────────────────────────────────────────────────────────────

    /**
     * Verify a presented token (HMAC + DB lookup, NO consume). Used by GET
     * /revert?token=... to render the confirm page.
     */
    fun lookupRevert(token: String): RevertLookup {
        // Per-branch counter — sealed-result methods can't use the throw-based
        // `instrument` helper because the unhappy paths return values rather
        // than throw. Result tags map onto RevertLookup variants 1:1.
        val outcome = when (val r = revertTokenService.verify(token)) {
            is HmacTokenVerifyResult.Valid -> {
                val tokenHash = sha256(token)
                val pending = pendingChangeRepository.findActiveRevertable(tokenHash, clock.instant())
                if (pending == null) {
                    RevertLookup.Expired // either already consumed or window passed
                } else {
                    RevertLookup.Renderable(maskEmail(pending.newEmail))
                }
            }
            HmacTokenVerifyResult.Expired -> RevertLookup.Expired
            HmacTokenVerifyResult.Tampered, HmacTokenVerifyResult.Malformed -> RevertLookup.Invalid
        }
        recordAction(
            "revert_lookup",
            when (outcome) {
                is RevertLookup.Renderable -> "success"
                // Expired: legitimate user clicked a stale link past the 24h
                // window. Normal UX friction.
                RevertLookup.Expired -> "rejected"
                // Invalid: HMAC-forged or structurally-malformed token. Either
                // an attacker probing the surface or a corrupted email-client
                // URL transformation. Distinct tag so an alert on `tampered`
                // can fire without false-positives from stale-link clicks.
                RevertLookup.Invalid -> "tampered"
            },
        )
        return outcome
    }

    /**
     * Atomically consume the revert token + roll back identity. Single-use
     * guaranteed by the UPDATE-RETURNING in
     * [PendingEmailChangeRepository.consumeRevertAtomic].
     */
    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun executeRevert(token: String): RevertOutcome {
        val outcome = doExecuteRevert(token)
        // Per-branch counter (sealed result, see lookupRevert KDoc above).
        recordAction(
            "revert_execute",
            when (outcome) {
                is RevertOutcome.Reverted -> "success"
                // Same Expired vs Invalid distinction as lookupRevert above.
                RevertOutcome.Expired -> "rejected"
                RevertOutcome.Invalid -> "tampered"
            },
        )
        return outcome
    }

    private fun doExecuteRevert(token: String): RevertOutcome {
        // Exhaustive `when` (matches lookupRevert) — a new HmacTokenVerifyResult
        // variant added later will fail-compile here instead of silently mapping
        // to RevertOutcome.Invalid via an `else` arm. Catches sealed-interface
        // drift at the call site rather than hiding it behind a default.
        val verifyResult = revertTokenService.verify(token)
        when (verifyResult) {
            is HmacTokenVerifyResult.Valid -> { /* fall through to consume */ }
            HmacTokenVerifyResult.Expired -> return RevertOutcome.Expired
            HmacTokenVerifyResult.Tampered, HmacTokenVerifyResult.Malformed -> return RevertOutcome.Invalid
        }
        val tokenHash = sha256(token)

        // Find first to grab the user-context for downstream notification; the
        // consume below is atomic single-use regardless of read-then-write race.
        val pending = pendingChangeRepository.findActiveRevertable(tokenHash, clock.instant())
            ?: return RevertOutcome.Expired

        val updated = pendingChangeRepository.consumeRevertAtomic(tokenHash, clock.instant())
        if (updated == 0) return RevertOutcome.Expired // race: someone else just consumed it

        // Roll back identity — same row, original providerUserId.
        val identity = findVerifiedEmail(pending.user.id!!)
            ?: throw IllegalStateException("EMAIL identity vanished mid-revert for user ${pending.user.id}")
        // Stage 3 review (code MED, mirror of phone H1) — defence-in-depth:
        // with cooldown (48h) > revert window (24h) a sequential A→B→C
        // scenario where C is current and we try to roll back B→A should
        // be impossible. But if those properties ever drift (admin tool
        // bypasses cooldown, clock skew), we must NOT silently overwrite
        // C with A. The token is already consumed (consumeRevertAtomic
        // returned 1), surface as Expired without mutating.
        if (identity.providerUserId != pending.newEmail) {
            log.warn(
                "executeRevert: identity drift detected for userId={} — expected providerUserId={}, found={}. " +
                    "Token consumed without rollback to avoid overwriting subsequent change.",
                pending.user.id, maskEmail(pending.newEmail), maskEmail(identity.providerUserId),
            )
            meterRegistry?.counter("email.management.revert.identity_drift")?.increment()
            return RevertOutcome.Expired
        }
        identity.providerUserId = pending.oldEmail
        userAuthIdentityRepository.save(identity)

        auditService.log(
            action = "EMAIL_CHANGE_REVERTED",
            actorId = pending.user.id,
            entityType = "EMAIL",
            entityId = maskEmail(pending.newEmail) + " → " + maskEmail(pending.oldEmail),
        )

        // Drop the booking-guard cache so subsequent bookings see the rolled-back
        // address (likely the original verified one, no longer suppressed).
        emailVerificationGuard.invalidate(pending.user.id!!)

        return RevertOutcome.Reverted(
            oldEmail = pending.oldEmail,
            newEmail = pending.newEmail,
            userLocale = pending.user.preferredLanguage,
            userRole = pending.user.role,
        )
    }

    // ── observability helpers (PR-11) ──────────────────────────────────────────

    /**
     * Wraps a service action's body so success / rejected / error outcomes
     * flow into `email.management.action{action,result}` automatically.
     * Exceptions are rethrown unchanged — the wrapper is observability-only.
     *
     *  - `success`  → block returned normally
     *  - `rejected` → BusinessRuleException (user-facing 4xx; cooldown, taken, etc.)
     *  - `error`    → anything else (DB outage, SES blip propagating, etc.)
     *
     * **Limitation — SERIALIZABLE commit failures are NOT counted here.**
     * @Transactional(SERIALIZABLE) is a Spring AOP proxy boundary. The proxy
     * opens the tx, calls our wrapped body, receives the normal return, THEN
     * commits. If Postgres raises SQLState 40001 on commit, the throw happens
     * AFTER our `instrument()` already recorded `result=success`. A `catch
     * CannotSerializeTransactionException` here would be dead code for
     * proxy-invoked methods (which all production paths are).
     *
     * Side-effect of this limitation: the rare commit-time conflict
     * over-counts as `success` by 1 AND under-counts as something with
     * specific `result` by 1. Realistically this is sub-permille frequency in
     * production. Cross-reference [GlobalExceptionHandler.handleSerializationConflict]
     * logs (logged at WARN level) to count conflicts when needed for forensic
     * audit.
     *
     * For methods that return a sealed-result (revert lookup/execute) the
     * caller emits the counter explicitly per branch — the throw-based
     * tagging here would always read "success" because the unhappy paths
     * are non-throwing return values.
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
        meterRegistry?.counter("email.management.action", "action", action, "result", result)?.increment()
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private fun findVerifiedEmail(userId: UUID): UserAuthIdentity? =
        userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(
            userId = userId,
            provider = AuthProvider.EMAIL,
        )

    private fun isEmailTakenByAnotherUser(email: String, excludingUserId: UUID): Boolean {
        val identity = userAuthIdentityRepository.findByProviderAndProviderUserId(AuthProvider.EMAIL, email)
        return identity != null && identity.user.id != excludingUserId && identity.verified
    }

    private fun randomNonce(): String {
        val b = ByteArray(NONCE_LENGTH_BYTES)
        rng.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    // Audit-R4 — ThreadLocal-cached MessageDigest avoids the JCA
    // Provider-registry lock on every confirmChange / executeRevert.
    // Declared before first use per PR-40 review LOW-1.
    private val sha256Cache: ThreadLocal<MessageDigest> =
        ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }

    private fun sha256(s: String): String {
        val digest = sha256Cache.get().digest(s.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /**
     * `n***@example.com` — show first char of local part, mask rest, keep domain.
     * Sent in the email-change-alert to OLD inbox so a compromise of OLD doesn't
     * also reveal the takeover target. Also used in audit metadata.
     */
    internal fun maskEmail(email: String): String {
        val at = email.indexOf('@')
        if (at <= 0) return "***" // malformed — log placeholder
        val local = email.substring(0, at)
        val domain = email.substring(at)
        val firstChar = local.first()
        return "$firstChar***$domain"
    }

    private companion object {
        const val NONCE_LENGTH_BYTES = 12

        // PR-33 §9.3 row 1. 5 minutes matches the plan's specified threshold
        // — short enough that the attacker's "set password → change email"
        // sequence falls inside it, long enough that a legitimate self-recovery
        // flow (user notices the breach, changes password, then updates email
        // on the same screen session) also falls inside it. The detector emits
        // for both; ops triages from the metric + audit metadata.
        val SUSPICIOUS_EMAIL_AFTER_PASSWORD_WINDOW: Duration = Duration.ofMinutes(5)

        // PR-36 §9.3 row 2. 10 minutes matches the plan's spec — wider
        // than the 5-min password window because a user who legitimately
        // sets up a new device has more reason to update their email
        // shortly after (account-recovery clean-up, address-change
        // alongside device-change). Wider window = more false positives
        // we accept in exchange for catching slower attacks where the
        // adversary takes longer to pivot from device-takeover to
        // contact-takeover.
        val SUSPICIOUS_EMAIL_AFTER_DEVICE_CHANGE_WINDOW: Duration = Duration.ofMinutes(10)
    }

    // ── outcome types — caller (controller) uses these to drive notifications ──

    data class ChangeOutcome(
        val oldEmail: String,
        val newEmail: String,
        val revertToken: String,
        val revertExpiresAt: Instant,
        val userLocale: Language,
        /**
         * Роль владельца ящика — нужна контроллеру, чтобы выбрать брендовый шаблон
         * (`email-change-alert-admin` / `-support`). Носится здесь по той же причине,
         * что и [userLocale]: в момент отправки письма пользователь уже не под рукой,
         * а лезть в репозиторий второй раз ради одного поля — лишний запрос.
         * Аудит 2026-08-01: без неё сотрудникам уходил клиентский шаблон.
         */
        val userRole: com.qleex.users.enums.Role,
    )

    sealed interface RevertLookup {
        /**
         * Token verified + active row found. Renders confirm page.
         *
         * Audit-A2: previously carried a misleadingly-named
         * `oldEmailDomain` field that was actually populated with the
         * full unmasked old email. The controller never read it (the
         * confirm-page renderer only takes [maskedNewEmail]), but the
         * field name invited a future addition that would leak the
         * full address to any revert-token holder. Dropped entirely
         * rather than masked-and-renamed — easier to refuse the
         * temptation when the surface doesn't exist.
         */
        data class Renderable(val maskedNewEmail: String) : RevertLookup
        /** Token cryptographically valid but window passed or already consumed. */
        data object Expired : RevertLookup
        /** Token tampered or malformed. */
        data object Invalid : RevertLookup
    }

    sealed interface RevertOutcome {
        data class Reverted(
            val oldEmail: String,
            val newEmail: String,
            val userLocale: Language,
            /** Роль владельца — выбирает брендовый шаблон, см. ChangeOutcome.userRole. */
            val userRole: com.qleex.users.enums.Role,
        ) : RevertOutcome
        data object Expired : RevertOutcome
        data object Invalid : RevertOutcome
    }
}
