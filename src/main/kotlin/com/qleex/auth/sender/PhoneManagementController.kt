package com.qleex.auth.sender

import com.qleex.auth.ReAuthService
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.response.ApiResponse
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Clock

/**
 * Public + authenticated phone-management surface (Stage 3 of plan
 * `snazzy-swinging-river.md`). Mirror of `EmailManagementController`.
 *
 * Routes (all gated by `app.phone.management.enabled=true` via
 * @ConditionalOnProperty — disabled flag = controller bean absent = 404 on
 * every route automatically):
 *
 *  POST /api/v1/app/me/phone/add
 *       body: { phone }
 *       → 200 with `{ ttlSeconds }` (no code leak)
 *
 *  POST /api/v1/app/me/phone/verify-add
 *       body: { phone, code }
 *
 *  POST /api/v1/app/me/phone/change-request
 *       step-up auth required
 *       body: { newPhone }
 *
 *  POST /api/v1/app/me/phone/change-confirm
 *       step-up auth required
 *       body: { newPhone, code }
 *       Sends alert SMS with revert link to OLD number after commit.
 *
 *  GET  /api/v1/public/phone/revert?t=...
 *       Public — token IS the auth. Renders HTML confirm page (no execute).
 *       Defends against SMS-link-preview pre-fetch consuming the single-use token.
 *
 *  POST /api/v1/public/phone/revert?t=...
 *       Public — executes the revert (confirm page POSTs here on click).
 *
 * **Staff routing**: this controller is wired to client + master sub-sites
 * only — every `/api/v1/app/me/phone` route is authenticated; admin/support
 * sessions coming through this path would be rejected at the service layer by
 * [PhoneManagementService.rejectIfStaff]. The canonical signup for staff is
 * email-OTP only, so a staff session arriving here means either a legacy
 * phone-linked staff account or a session-replay across audiences.
 *
 * **Query param name**: revert URL uses `?t=` (not `?token=`) to keep the
 * SMS body short. A 24-hour AWS SNS/SMSC-RU billable segment is 70 UCS-2
 * chars; the host + path + `?t=` + 24-char base64 nonce + 36-char UUID +
 * 10-char epoch = roughly 100 chars, already 2 segments. Anything shorter
 * matters.
 */
@RestController
@RequestMapping
@ConditionalOnProperty(
    prefix = "app.phone.management",
    name = ["enabled"],
    havingValue = "true",
)
class PhoneManagementController(
    private val service: PhoneManagementService,
    private val reAuthService: ReAuthService,
    private val smsSender: SmsSender,
    private val managementProperties: PhoneManagementProperties,
    private val appUrlProperties: AppUrlProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(PhoneManagementController::class.java)

    // ── add ──────────────────────────────────────────────────────────────────

    @PostMapping("/api/v1/app/me/phone/add")
    fun add(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: PhoneAddRequestDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PhoneRequestAck>> {
        // Anti-abuse layers for phone management:
        //   - RateLimitFilter category `phone_mgmt_request` (10/hr per IP, fail-closed)
        //     covers add + verify-add + change-request — see RateLimitFilter.resolveCategory
        //   - OtpCodeService per-(identifier × type) cooldown + rate limit
        //   - Service-layer 48h cooldown (change only) + 1-active-pending check
        // Step-up required (review S1): attaching a phone identity is an account-
        // mutation that, once `PHONE_AUTH_ENABLED` flips ON, enables sign-in via
        // that SIM. A stolen-AT attacker who attaches their own number without
        // step-up effectively waits out the gating flag to convert AT-compromise
        // into permanent account takeover. Same requirement as change-* paths.
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, userId)
        service.requestAdd(user, dto.phone)
        return ResponseEntity.ok(
            ApiResponse.success(PhoneRequestAck(ttlSeconds = managementProperties.otpTtlSeconds)),
        )
    }

    @PostMapping("/api/v1/app/me/phone/verify-add")
    fun verifyAdd(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: PhoneAddVerifyDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PhoneVerifyResponse>> {
        // Step-up also on verify-add (review S1): without it, a stolen AT plus a
        // legitimately-acquired OTP (e.g. attacker's own SIM that the victim
        // typed during /add via social-engineering) lets the attacker finalise
        // attachment of their number without re-auth. The step-up marker is
        // single-use (GETDEL in ReAuthService) so verify-add consumes its own.
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, userId)
        service.verifyAdd(user, dto.phone, dto.code)
        return ResponseEntity.ok(ApiResponse.success(PhoneVerifyResponse(verified = true)))
    }

    // ── change ───────────────────────────────────────────────────────────────

    @PostMapping("/api/v1/app/me/phone/change-request")
    fun changeRequest(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: PhoneChangeRequestDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PhoneRequestAck>> {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, userId)
        service.requestChange(user, dto.newPhone)
        return ResponseEntity.ok(
            ApiResponse.success(PhoneRequestAck(ttlSeconds = managementProperties.otpTtlSeconds)),
        )
    }

    @PostMapping("/api/v1/app/me/phone/change-confirm")
    fun changeConfirm(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: PhoneChangeVerifyDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PhoneVerifyResponse>> {
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, user.id!!)

        val outcome = service.confirmChange(user, dto.newPhone, dto.code)
        // Send alert SMS to OLD number AFTER the transactional change-confirm
        // commits so an SMS-gateway blip doesn't roll back the identity swap.
        //
        // Review H2 (code-reviewer) — dispatch retry on a virtual thread so
        // the HTTP request thread returns immediately. Previously this
        // blocked the Tomcat worker for up to 6s under full-failure backoff;
        // a slow-gateway incident would exhaust the request pool (Tomcat
        // default 200 threads × 6s = 1200 user-seconds of blocked capacity
        // per concurrent change-confirm). Virtual threads carry no platform-
        // thread cost while sleeping, so the retry can backoff freely. Same
        // pattern as `PhoneCodeDeliveryService.scheduleFallbackCheck`.
        //
        // If the alert eventually fails all retries the user has already
        // seen the success toast — the CRITICAL log + counter is what ops
        // sees, then they manually contact the owner via the OLD email.
        val userId = user.id
        Thread.startVirtualThread {
            if (!attemptAlertSmsWithRetry(outcome)) {
                log.error(
                    "[CRITICAL] sendPhoneChangeAlert FAILED after retries for userId={} oldPhone={} — " +
                        "user has no revert-link SMS; ops must investigate SMS gateway + manually notify owner.",
                    userId, service.maskPhone(outcome.oldPhone),
                )
            }
        }
        return ResponseEntity.ok(ApiResponse.success(PhoneVerifyResponse(verified = true)))
    }

    // ── active pending + cancel (authenticated UI) ───────────────────────────

    /**
     * Returns the user's active pending phone change (24h revert window) or
     * 200 with `data = null` when none exists. Used by the security page to
     * surface the "you have a pending change, cancel?" banner without
     * forcing the user to find the SMS revert link.
     *
     * Read-only — no step-up. The fields are bounded (masked phones +
     * timestamps) and never expose the revert token.
     */
    @GetMapping("/api/v1/app/me/phone/pending")
    fun pending(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<PendingPhoneChangeDto?>> {
        val active = service.getActiveChange(user)
        val dto = active?.let {
            PendingPhoneChangeDto(
                oldPhoneMasked = service.maskPhone(it.oldPhone),
                newPhoneMasked = service.maskPhone(it.newPhone),
                createdAt = it.createdAt,
                revertExpiresAt = it.revertExpiresAt,
            )
        }
        return ResponseEntity.ok(ApiResponse.success(dto))
    }

    /**
     * Cancel the user's active pending change from the authenticated UI.
     * Step-up'd, mirroring the rest of the mutating phone-management
     * surface. Idempotent: returns 200 success even when no active row
     * (caller treats as already-cancelled).
     */
    @DeleteMapping("/api/v1/app/me/phone/change")
    fun changeCancel(
        @AuthenticationPrincipal user: User,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<PhoneChangeCancelResponse>> {
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, userId)
        val outcome = service.cancelActiveChange(user)
        val response = when (outcome) {
            is PhoneManagementService.CancelOutcome.Cancelled,
            is PhoneManagementService.CancelOutcome.CancelledWithIdentityDrift -> PhoneChangeCancelResponse(cancelled = true)
            PhoneManagementService.CancelOutcome.NoActive -> PhoneChangeCancelResponse(cancelled = false)
        }
        return ResponseEntity.ok(ApiResponse.success(response))
    }

    // ── revert (public) ──────────────────────────────────────────────────────

    @GetMapping("/api/v1/public/phone/revert", produces = [MediaType.TEXT_HTML_VALUE])
    fun revertPage(@RequestParam("t") token: String): ResponseEntity<String> {
        // Two-step: GET renders confirm page, POST executes. Defeats SMS-link-
        // preview consumption (some carrier MMSCs / spam scanners GET the link).
        return when (val r = service.lookupRevert(token)) {
            is PhoneManagementService.RevertLookup.Renderable -> htmlOk(renderConfirmPage(token, r.maskedNewPhone))
            PhoneManagementService.RevertLookup.Expired -> htmlStatus(HttpStatus.GONE, renderExpiredPage())
            PhoneManagementService.RevertLookup.Invalid -> htmlStatus(HttpStatus.BAD_REQUEST, renderInvalidPage())
        }
    }

    @PostMapping("/api/v1/public/phone/revert")
    fun revertExecute(@RequestParam("t") token: String): ResponseEntity<String> {
        val outcome = service.executeRevert(token)
        return when (outcome) {
            is PhoneManagementService.RevertOutcome.Reverted -> {
                // Best-effort SMS to OLD (restored) number confirming rollback.
                // If it fails, the rollback is still persisted — surface as a warn,
                // user already saw the success page.
                try {
                    val restoredMask = service.maskPhone(outcome.oldPhone)
                    smsSender.sendSms(
                        outcome.oldPhone,
                        "Qleex: смена номера отменена. Аккаунт снова на $restoredMask",
                    )
                } catch (e: Exception) {
                    log.warn("sendPhoneRevertedConfirmation failed: {}", e.message)
                }
                htmlOk(renderRevertedPage())
            }
            PhoneManagementService.RevertOutcome.Expired ->
                htmlStatus(HttpStatus.GONE, renderExpiredPage())
            PhoneManagementService.RevertOutcome.Invalid ->
                htmlStatus(HttpStatus.BAD_REQUEST, renderInvalidPage())
        }
    }

    // ── HTML helpers (same posture as EmailManagementController) ─────────────

    private val htmlCsp = "default-src 'self'; style-src 'self' 'unsafe-inline'; " +
        "script-src 'none'; font-src 'self'; img-src 'self' data:; " +
        "form-action 'self'; frame-ancestors 'none'; base-uri 'self'"

    private fun htmlOk(body: String): ResponseEntity<String> =
        ResponseEntity.ok()
            .header("Content-Security-Policy", htmlCsp)
            .header("Cache-Control", "private, no-store")
            .header("X-Content-Type-Options", "nosniff")
            .header("Referrer-Policy", "no-referrer")
            .contentType(MediaType.TEXT_HTML)
            .body(body)

    private fun htmlStatus(status: HttpStatus, body: String): ResponseEntity<String> =
        ResponseEntity.status(status)
            .header("Content-Security-Policy", htmlCsp)
            .header("Cache-Control", "private, no-store")
            .header("X-Content-Type-Options", "nosniff")
            .header("Referrer-Policy", "no-referrer")
            .contentType(MediaType.TEXT_HTML)
            .body(body)

    // ── auth helpers ─────────────────────────────────────────────────────────

    private fun requireBearerToken(request: HttpServletRequest): String {
        val header = request.getHeader("Authorization")
            ?: throw BadCredentialsException("Authorization header missing")
        val token = header.removePrefix("Bearer ").trim()
        if (token.isBlank()) throw BadCredentialsException("Bearer token missing")
        return token
    }

    /**
     * Bounded inline retry for the security-critical revert alert SMS. Same
     * posture as EmailManagementController.attemptAlertSendWithRetry — 3
     * attempts with 0 / 2 s / 4 s backoff. SMS body fits in one GSM-7 / two
     * UCS-2 segments at worst; if your SMS provider routes via a sub-1s API
     * the full failure adds ≤6 s of user-visible latency to change-confirm.
     */
    private fun attemptAlertSmsWithRetry(outcome: PhoneManagementService.ChangeOutcome): Boolean {
        val maxAttempts = 3
        val backoffMs = longArrayOf(0L, 2_000L, 4_000L)
        // Review L2: do NOT include the new number (even masked) in the alert
        // SMS body. An attacker who has compromised the OLD SIM can read this
        // SMS — leaking the last 2 digits of the new number gives them a
        // partial oracle for no operational benefit (the legitimate owner
        // already has the revert URL in hand, that's all they need).
        val revertUrl = appUrlProperties.clientUrl("/p/revert?t=${outcome.revertToken}")
        val body = "Qleex: номер на аккаунте изменён. Не вы? Отменить: $revertUrl"
        for (attempt in 0 until maxAttempts) {
            if (backoffMs[attempt] > 0) {
                try { Thread.sleep(backoffMs[attempt]) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            try {
                smsSender.sendSms(outcome.oldPhone, body)
                if (attempt > 0) {
                    log.warn(
                        "sendPhoneChangeAlert recovered on attempt {} for maskedOldPhone={}",
                        attempt + 1, service.maskPhone(outcome.oldPhone),
                    )
                }
                return true
            } catch (e: Exception) {
                log.warn(
                    "sendPhoneChangeAlert attempt {} of {} failed for maskedOldPhone={}: {}",
                    attempt + 1, maxAttempts, service.maskPhone(outcome.oldPhone), e.message,
                )
            }
        }
        return false
    }

    // ── HTML page renderers (Russian — Qleex UI primary locale) ──────────────

    private fun renderConfirmPage(token: String, maskedNewPhone: String): String = """
        <!doctype html><html lang="ru"><head><meta charset="utf-8">
        <title>Отменить смену номера · Qleex</title>
        <style>body{font-family:-apple-system,sans-serif;max-width:480px;margin:48px auto;padding:24px;color:#1A1625;background:#FAFAF8}
        button{background:#7C3AED;color:#fff;border:0;border-radius:12px;padding:14px 28px;font-size:15px;font-weight:600;cursor:pointer}
        h1{font-size:22px}p{color:#6B5F85}.phone{font-weight:600;color:#7C3AED}</style></head><body>
        <h1>Отменить смену номера?</h1>
        <p>Номер на вашем аккаунте Qleex был изменён на <span class="phone">${escapeAttr(maskedNewPhone)}</span>. Если это были не вы — нажмите кнопку, чтобы откатить изменение.</p>
        <form method="POST" action="/api/v1/public/phone/revert?t=${escapeAttr(token)}">
          <button type="submit">Отменить смену</button>
        </form>
        </body></html>
        """.trimIndent()

    private fun renderExpiredPage(): String = """
        <!doctype html><html lang="ru"><head><meta charset="utf-8"><title>Срок отмены истёк · Qleex</title>
        <style>body{font-family:-apple-system,sans-serif;max-width:480px;margin:48px auto;padding:24px;color:#1A1625;background:#FAFAF8}h1{font-size:22px}p{color:#6B5F85}</style>
        </head><body><h1>Срок отмены истёк</h1>
        <p>24-часовое окно отмены закончилось. Номер остаётся новым. Если это была ошибка — обратитесь в поддержку.</p>
        </body></html>
        """.trimIndent()

    private fun renderInvalidPage(): String = """
        <!doctype html><html lang="ru"><head><meta charset="utf-8"><title>Ссылка недействительна · Qleex</title>
        <style>body{font-family:-apple-system,sans-serif;max-width:480px;margin:48px auto;padding:24px;color:#1A1625;background:#FAFAF8}h1{font-size:22px}p{color:#6B5F85}</style>
        </head><body><h1>Ссылка недействительна</h1>
        <p>Эта ссылка повреждена или уже была использована.</p>
        </body></html>
        """.trimIndent()

    private fun renderRevertedPage(): String = """
        <!doctype html><html lang="ru"><head><meta charset="utf-8"><title>Готово · Qleex</title>
        <style>body{font-family:-apple-system,sans-serif;max-width:480px;margin:48px auto;padding:24px;color:#1A1625;background:#FAFAF8}h1{font-size:22px}p{color:#6B5F85}</style>
        </head><body><h1>Смена номера отменена</h1>
        <p>Номер на вашем аккаунте Qleex остался прежним.</p>
        </body></html>
        """.trimIndent()

    /**
     * Defence-in-depth attribute escaping. The token alphabet is URL-safe-base64
     * + dot — does not contain any of these characters today. Escapes the full
     * set so that if the token format ever changes, the confirm page does not
     * become an XSS surface.
     */
    private fun escapeAttr(s: String): String =
        s.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
}

// ── DTOs ───────────────────────────────────────────────────────────────────

/**
 * Bean-Validation guard (review M3): `@Size(max = 24)` caps the input before
 * `PhoneNormalizer.normalize` allocates a digit-only copy. E.164 max is 15
 * digits + `+` + formatting noise (spaces, dashes, parens) — 24 fits any
 * realistic input. The `@Pattern` rejects obviously-malicious input
 * (control chars, unicode, SQL-shaped tokens) before service.
 *
 * Pattern intentionally loose: allows `+7 (999) 123-45-67`, `8-999-123-45-67`,
 * `+79991234567`. Server-side `PhoneNormalizer` is the canonical validator
 * and rejects anything not RU-format with `OTP_INVALID_IDENTIFIER`.
 */
data class PhoneAddRequestDto(
    @field:NotBlank
    @field:Size(max = 24, message = "Phone too long")
    @field:Pattern(regexp = "^[+0-9][0-9 ()\\-]{6,23}$", message = "Phone has invalid characters")
    val phone: String,
)

/**
 * Stage 3 review H3 (code-reviewer) — distinct DTO for the change-* paths.
 * Reusing `PhoneAddRequestDto.phone` for `change-request` made the wire-level
 * field name read as "the phone" rather than "the NEW phone", a contract
 * invisible to OpenAPI consumers. Separate DTO with [newPhone] makes the
 * intent explicit. Mirrors the analogous EmailChangeRequestDto introduced in
 * the same commit.
 */
data class PhoneChangeRequestDto(
    @field:NotBlank
    @field:Size(max = 24, message = "Phone too long")
    @field:Pattern(regexp = "^[+0-9][0-9 ()\\-]{6,23}$", message = "Phone has invalid characters")
    val newPhone: String,
)

data class PhoneAddVerifyDto(
    @field:NotBlank
    @field:Size(max = 24, message = "Phone too long")
    @field:Pattern(regexp = "^[+0-9][0-9 ()\\-]{6,23}$", message = "Phone has invalid characters")
    val phone: String,
    @field:NotBlank
    @field:Pattern(regexp = "\\d{6}", message = "OTP must be 6 digits")
    val code: String,
)

data class PhoneChangeVerifyDto(
    @field:NotBlank
    @field:Size(max = 24, message = "Phone too long")
    @field:Pattern(regexp = "^[+0-9][0-9 ()\\-]{6,23}$", message = "Phone has invalid characters")
    val newPhone: String,
    @field:NotBlank
    @field:Pattern(regexp = "\\d{6}", message = "OTP must be 6 digits")
    val code: String,
)

/**
 * Deprecated alias kept temporarily — pre-rename callers may still reference
 * this name. Removed after one release cycle.
 */
@Deprecated("Use PhoneAddVerifyDto or PhoneChangeVerifyDto", ReplaceWith("PhoneAddVerifyDto"))
typealias PhoneVerifyDto = PhoneAddVerifyDto

data class PhoneRequestAck(val ttlSeconds: Long)

data class PhoneVerifyResponse(val verified: Boolean)

/**
 * Returned by `GET /me/phone/pending` and the security-page banner.
 * Both phones are masked (e.g. `+7 9•• ••• •• 67`) — never expose the
 * raw E.164 to the client, neither for old nor new (the user already
 * knows; non-owner viewers must not see either).
 */
data class PendingPhoneChangeDto(
    val oldPhoneMasked: String,
    val newPhoneMasked: String,
    val createdAt: java.time.Instant,
    val revertExpiresAt: java.time.Instant,
)

/**
 * Returned by `DELETE /me/phone/change`. `cancelled=false` when the
 * call was a no-op (no active row) — caller treats it as success and
 * just refetches the pending lookup.
 */
data class PhoneChangeCancelResponse(val cancelled: Boolean)
