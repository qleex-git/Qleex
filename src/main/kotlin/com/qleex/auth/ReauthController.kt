package com.qleex.auth

import com.qleex.audit.AuditService
import com.qleex.auth.mfa.StaffMfaService
import com.qleex.auth.otp.OTP_CODE_MESSAGE
import com.qleex.auth.otp.OTP_CODE_REGEX
import com.qleex.auth.otp.OtpCodeService
import com.qleex.auth.otp.OtpType
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ApiResponse
import com.qleex.common.response.ErrorCode
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import io.micrometer.core.instrument.MeterRegistry
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import org.slf4j.LoggerFactory
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.time.Instant

/**
 * Step-up re-authentication endpoint. Stage 4 prerequisite that also unblocks
 * Stage 3 phone / email management flows (which already invoke
 * [ReAuthService.requireStepUp] on their change-* endpoints but had no caller
 * for [ReAuthService.markStepUpPassed]).
 *
 * Flow:
 *  1. User wants to perform a sensitive action (change email/phone, connect
 *     identity, disconnect identity).
 *  2. FE detects step-up needed → asks user to request a fresh OTP via the
 *     existing `/auth/phone/request` or `/auth/email/request` endpoints (these
 *     send an OTP to the user's already-verified phone / email).
 *  3. User enters the OTP into the StepUpModal → FE POSTs here.
 *  4. We verify the OTP belongs to the user's own verified identity (phone or
 *     email) and call [ReAuthService.markStepUpPassed] to plant the
 *     single-use Redis marker (5-min TTL).
 *  5. FE retries the original mutation → backend [requireStepUp] consumes the
 *     marker atomically (GETDEL) → mutation succeeds.
 *
 * **Why OTPs against verified identifiers only**: the same OTP types used at
 * login (PHONE / EMAIL) are accepted, so the user re-proves possession of an
 * existing channel. This deliberately does NOT accept PHONE_ADD / PHONE_CHANGE
 * / EMAIL_ADD / EMAIL_CHANGE OTPs — those belong to specific management flows.
 *
 * **Rate-limit**: routed to existing `verify` category (10/min/IP) — same
 * posture as OTP verification at login. The single-use marker means even
 * within the cap a bad actor with a leaked OTP gets at most one consumed
 * step-up per intercept.
 *
 * **Audit**: `STEP_UP_PASSED` on success, `STEP_UP_FAILED` on bad OTP. No
 * audit on missing-verified-identity (covered by the BusinessRuleException
 * envelope and existing per-action audits).
 */
@RestController
class ReauthController(
    private val reAuthService: ReAuthService,
    private val otpCodeService: OtpCodeService,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val staffMfaService: StaffMfaService,
    private val auditService: AuditService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(ReauthController::class.java)

    @PostMapping("/api/v1/app/me/auth/reauth")
    fun reauth(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: ReauthRequestDto,
    ): ResponseEntity<ApiResponse<ReauthResponseDto>> {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }

        // Iterate the user's verified phone + email identities and try each as
        // an OTP target. The first one that verifies wins. We do NOT leak
        // which identifier the OTP matched against — a single counter increment
        // + audit on success, generic failure otherwise.
        // FE specifies which channel the OTP belongs to so we don't
        // increment attempts on an unrelated OTP row when trying the other.
        val (otpType, expectedProvider) = when (dto.channel) {
            ReauthChannel.PHONE -> OtpType.PHONE to AuthProvider.PHONE
            ReauthChannel.EMAIL -> OtpType.EMAIL to AuthProvider.EMAIL
        }

        val identity = userAuthIdentityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == expectedProvider && it.verified }
            ?: throw BusinessRuleException(
                when (dto.channel) {
                    ReauthChannel.PHONE -> "У вас нет подтверждённого телефона"
                    ReauthChannel.EMAIL -> "У вас нет подтверждённого email"
                },
                ErrorCode.VALIDATION_ERROR,
            )

        val verified = runCatching {
            otpCodeService.verify(identity.providerUserId, otpType, dto.otp)
        }.getOrDefault(false)

        if (!verified) {
            auditService.log(
                action = "STEP_UP_FAILED",
                actorId = userId,
                entityType = "AUTH",
                metadata = """{"channel":"${dto.channel.name}"}""",
            )
            meterRegistry.counter("auth.step_up.result", "result", "failed", "channel", dto.channel.name).increment()
            throw BusinessRuleException("Неверный код", ErrorCode.OTP_MAX_ATTEMPTS)
        }

        // Stage 4 review K-H1 — markStepUpPassed returns both issuedAt +
        // expiresAt. Previously we hardcoded `+5min` here, duplicating the
        // DEFAULT_MARKER_TTL constant. If that constant changes, the FE was
        // told a wrong expiry; now the source of truth is the service.
        val mark = reAuthService.markStepUpPassed(userId)
        val expiresAt = mark.expiresAt

        auditService.log(
            action = "STEP_UP_PASSED",
            actorId = userId,
            entityType = "AUTH",
            metadata = """{"channel":"${dto.channel.name}"}""",
        )
        meterRegistry.counter("auth.step_up.result", "result", "success", "channel", dto.channel.name).increment()

        return ResponseEntity.ok(
            ApiResponse.success(ReauthResponseDto(stepUpExpiresAt = expiresAt)),
        )
    }

    /**
     * WebAuthn step-up — options. For enrolled staff (the sticky-method population), step-up uses a
     * passkey assertion rather than an OTP, so a phishing-resistant login can't be downgraded to OTP
     * for an equally-sensitive re-auth. Returns the `navigator.credentials.get` JSON.
     * Throws if the caller has no passkey (StaffMfaService.startAssertion) → FE falls back to OTP.
     */
    @PostMapping("/api/v1/app/me/auth/reauth/webauthn/options")
    fun reauthWebauthnOptions(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<String>> {
        requireStaff(user)
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        return ResponseEntity.ok(ApiResponse.success(staffMfaService.startAssertion(userId)))
    }

    /** WebAuthn step-up — verify the assertion, then plant the same single-use marker as the OTP path. */
    @PostMapping("/api/v1/app/me/auth/reauth/webauthn/verify")
    fun reauthWebauthnVerify(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: ReauthWebauthnVerifyDto,
    ): ResponseEntity<ApiResponse<ReauthResponseDto>> {
        requireStaff(user)
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        try {
            staffMfaService.finishAssertion(userId, dto.assertion)
        } catch (e: BadCredentialsException) {
            auditService.log(
                action = "STEP_UP_FAILED", actorId = userId, entityType = "AUTH",
                metadata = """{"channel":"WEBAUTHN"}""",
            )
            meterRegistry.counter("auth.step_up.result", "result", "failed", "channel", "WEBAUTHN").increment()
            throw BusinessRuleException("Проверка passkey не пройдена", ErrorCode.OTP_MAX_ATTEMPTS)
        }
        val mark = reAuthService.markStepUpPassed(userId)
        auditService.log(
            action = "STEP_UP_PASSED", actorId = userId, entityType = "AUTH",
            metadata = """{"channel":"WEBAUTHN"}""",
        )
        meterRegistry.counter("auth.step_up.result", "result", "success", "channel", "WEBAUTHN").increment()
        return ResponseEntity.ok(ApiResponse.success(ReauthResponseDto(stepUpExpiresAt = mark.expiresAt)))
    }

    // WebAuthn passkeys are staff-only; reject non-staff before any credential lookup (mirrors
    // StaffMfaController) so a CLIENT/MASTER can't probe enrollment via the step-up surface.
    private fun requireStaff(user: User) {
        if (!user.role.isStaff) throw BusinessRuleException("Доступно только сотрудникам")
    }
}

data class ReauthWebauthnVerifyDto(
    @field:NotBlank
    val assertion: String,
)

data class ReauthRequestDto(
    @field:NotBlank
    @field:Pattern(regexp = OTP_CODE_REGEX, message = OTP_CODE_MESSAGE)
    val otp: String,
    /**
     * Which channel the OTP belongs to. Avoids us incrementing attempts on
     * an unrelated OTP row when guessing the channel server-side.
     */
    val channel: ReauthChannel,
)

enum class ReauthChannel { PHONE, EMAIL }

data class ReauthResponseDto(
    /**
     * When the step-up marker expires. FE uses this to decide whether to
     * fast-path subsequent mutations or re-prompt for OTP. The marker itself
     * is single-use (GETDEL) regardless of TTL — this is informational only.
     */
    val stepUpExpiresAt: Instant,
)
