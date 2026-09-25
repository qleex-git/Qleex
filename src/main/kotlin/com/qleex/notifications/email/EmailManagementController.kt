package com.qleex.notifications.email

import com.qleex.auth.ReAuthService
import com.qleex.auth.otp.OTP_CODE_MESSAGE
import com.qleex.auth.otp.OTP_CODE_REGEX
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.json.NormalizedEmailDeserializer
import com.qleex.common.response.ApiResponse
import com.qleex.common.response.ErrorCode
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.security.ClientIpResolver
import com.qleex.security.TurnstileActions
import com.qleex.security.TurnstileService
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import java.time.Clock
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.annotation.JsonDeserialize

/**
 * Public + authenticated email-management surface (PR-3 of email-system plan §1.1).
 *
 * Routes:
 *  POST /api/v1/app/me/email/add
 *       body: { email }
 *       → 200 with `{ requestedAt, ttlSeconds }` shape (no leak of code)
 *
 *  POST /api/v1/app/me/email/verify-add
 *       body: { email, code }
 *       → 200 with the freshly-attached email's verified flag in payload
 *
 *  POST /api/v1/app/me/email/change-request
 *       step-up auth required (recent JWT iat + fresh-OTP marker)
 *       body: { newEmail }
 *
 *  POST /api/v1/app/me/email/change-confirm
 *       step-up auth required
 *       body: { newEmail, code }
 *       Sends alert + revert link to old; sends final confirmation to both.
 *
 *  GET  /api/v1/public/email/revert?token=...
 *       Public — token IS the auth. Renders an HTML confirm page (no execute).
 *       Defends against mailbox-scanner pre-fetch consuming the single-use token.
 *
 *  POST /api/v1/public/email/revert?token=...
 *       Public — actually executes the revert (the page above POSTs here on
 *       button click). Atomic single-use UPDATE-RETURNING in the service.
 *
 * Master flag `app.email.management.enabled` defaults OFF; controller registration
 * gated via Spring's @ConditionalOnProperty so disabling the flag returns 404 on
 * every route automatically (no per-method check needed).
 */
@RestController
@RequestMapping
@ConditionalOnProperty(
    prefix = "app.email.management",
    name = ["enabled"],
    havingValue = "true",
)
class EmailManagementController(
    private val service: EmailManagementService,
    private val reAuthService: ReAuthService,
    private val lifecycleEmailService: LifecycleEmailService,
    private val managementProperties: EmailManagementProperties,
    private val appUrlProperties: AppUrlProperties,
    private val turnstileService: TurnstileService,
    private val emailAbuseDetector: EmailAbuseDetector,
    private val emailDomainSignupThrottle: EmailDomainSignupThrottle,
    private val emailIpBlockSignupThrottle: EmailIpBlockSignupThrottle,
    private val emailDisposableDomainBlocklist: EmailDisposableDomainBlocklist,
    private val clientIpResolver: ClientIpResolver,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(EmailManagementController::class.java)

    // ── add ──────────────────────────────────────────────────────────────────

    @PostMapping("/api/v1/app/me/email/add")
    fun add(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: EmailAddRequestDto,
        @RequestHeader("X-Turnstile-Token", required = false) turnstileToken: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<EmailRequestAck>> {
        // Anti-abuse layered defence (PR-8 of plan §9.6 + §9.3 + PR-30 §9.2):
        //  1. Turnstile token bound to EMAIL_ADD_REQUEST action — Cloudflare's
        //     siteverify plus our backend action-binding rejects tokens issued
        //     for other forms even if widget keys leak.
        //  2. EmailDomainSignupThrottle — per-target-domain 10-in-1h cap.
        //     Catches the cluster case (one attacker-controlled domain across
        //     many stolen accounts). Exempts top-20 consumer domains
        //     (gmail/yandex/mail.ru/etc.). PR-30 §9.2.
        //  3. EmailAbuseDetector — per-user 3-unique-targets-in-1h freeze,
        //     orthogonal to per-IP rate-limit (which kicks in earlier in the
        //     filter chain at 10/h per IP via RateLimitFilter category
        //     `email_mgmt_request`).
        //
        // Order: Turnstile FIRST so a bot solving CAPTCHA still feeds the
        // detectors, but a bot failing CAPTCHA never touches Redis or the
        // OTP-issue path. Domain throttle BEFORE per-user detector — the
        // domain key has lower cardinality (one per domain vs one per user)
        // so the cheaper check goes first.
        // Resolve once — Turnstile verification + per-/24 throttle MUST
        // operate on the same IP value within a single request. PR-34
        // review HIGH.
        val clientIp = clientIpResolver.resolve(request)
        if (!turnstileService.verify(turnstileToken, clientIp, TurnstileActions.EMAIL_ADD_REQUEST)) {
            throw BusinessRuleException("Проверка CAPTCHA не пройдена", ErrorCode.EMAIL_TURNSTILE_FAILED)
        }
        // PR-35 §9.3 row 5 — disposable-email-domain blocklist (off by default,
        // flagged on per-environment). In-memory Set.contains — cheapest possible
        // check, goes before any Redis round-trip. Off-mode is a counter-only
        // no-op.
        emailDisposableDomainBlocklist.recordAndCheck(dto.email)
        // PR-34 §9.3 row 4 — per-/24 IP-block throttle. Inserted between
        // disposable-blocklist and per-domain because /24 key has lower
        // cardinality than per-domain (256 IPs per bucket vs one domain per
        // signup), so the cheaper Redis check goes first in the
        // cheapest-reject chain.
        emailIpBlockSignupThrottle.recordAndCheck(clientIp, dto.email)
        emailDomainSignupThrottle.recordAndCheck(dto.email)
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        emailAbuseDetector.recordAndCheck(userId, dto.email)
        service.requestAdd(user, dto.email)
        return ResponseEntity.ok(
            ApiResponse.success(EmailRequestAck(ttlSeconds = managementProperties.otpTtlSeconds)),
        )
    }

    @PostMapping("/api/v1/app/me/email/verify-add")
    fun verifyAdd(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: EmailAddVerifyDto,
    ): ResponseEntity<ApiResponse<EmailVerifyResponse>> {
        service.verifyAdd(user, dto.email, dto.code)
        return ResponseEntity.ok(ApiResponse.success(EmailVerifyResponse(verified = true)))
    }

    // ── change ───────────────────────────────────────────────────────────────

    @PostMapping("/api/v1/app/me/email/change-request")
    fun changeRequest(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: EmailChangeRequestDto,
        @RequestHeader("X-Turnstile-Token", required = false) turnstileToken: String?,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<EmailRequestAck>> {
        // Anti-abuse layered defence — same shape as /add (PR-8 of plan §9.6 + §9.3 + PR-30 §9.2).
        // Turnstile bound to EMAIL_CHANGE_REQUEST so a token issued for /add cannot
        // be replayed against /change-request. Domain throttle + per-user detector
        // + rate-limit applied in the same order. Step-up auth still required
        // AFTER anti-abuse so a frozen attacker can't probe the step-up surface.
        // Resolve once — see KDoc on /add path.
        val clientIp = clientIpResolver.resolve(request)
        if (!turnstileService.verify(turnstileToken, clientIp, TurnstileActions.EMAIL_CHANGE_REQUEST)) {
            throw BusinessRuleException("Проверка CAPTCHA не пройдена", ErrorCode.EMAIL_TURNSTILE_FAILED)
        }
        // PR-35 §9.3 row 5 — disposable-domain blocklist (same as /add path).
        emailDisposableDomainBlocklist.recordAndCheck(dto.newEmail)
        // PR-34 §9.3 row 4 — same per-/24 throttle as /add; see KDoc there.
        emailIpBlockSignupThrottle.recordAndCheck(clientIp, dto.newEmail)
        emailDomainSignupThrottle.recordAndCheck(dto.newEmail)
        val userId = requireNotNull(user.id) { "Authenticated user must have a persisted id" }
        emailAbuseDetector.recordAndCheck(userId, dto.newEmail)
        // Step-up auth: recent JWT iat AND a fresh-OTP Redis marker (consumed atomically).
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, userId)
        service.requestChange(user, dto.newEmail)
        return ResponseEntity.ok(
            ApiResponse.success(EmailRequestAck(ttlSeconds = managementProperties.otpTtlSeconds)),
        )
    }

    @PostMapping("/api/v1/app/me/email/change-confirm")
    fun changeConfirm(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: EmailChangeVerifyDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<EmailVerifyResponse>> {
        val token = requireBearerToken(request)
        reAuthService.requireStepUp(token, user.id!!)

        val outcome = service.confirmChange(user, dto.newEmail, dto.code)
        // Send alert + 2× confirmation AFTER the transactional change-confirm commits so a
        // Postbox blip doesn't roll back the identity swap.
        //
        // Review H2 (code-reviewer Stage 3) — dispatch all three sends on a
        // virtual thread so the HTTP request thread returns immediately.
        // Previously the synchronous alert-retry blocked the Tomcat worker
        // for up to 6s under full-failure backoff; under a Postbox incident
        // the thread pool was at risk of exhaustion. Virtual threads carry
        // no platform-thread cost while sleeping, so the bounded backoff
        // is free.
        val changedAt = outcome.revertExpiresAt.minusSeconds(managementProperties.revertWindowHours * 3600)
        val userId = user.id
        Thread.startVirtualThread {
            // Audit-R2 — the revert-alert is the security-critical link in
            // the change flow. The full architectural fix (outbox +
            // retry-processor with persisted delivery row) is tracked as a
            // larger refactor; the inline-retry here closes the most common
            // failure mode (transient Postbox 5xx / network blip).
            if (!attemptAlertSendWithRetry(outcome)) {
                log.error(
                    "[CRITICAL] sendEmailChangeAlert FAILED after retries for userId={} oldEmail={} — " +
                        "user has no revert-link email; ops must investigate Postbox + manually notify owner.",
                    userId, service.maskEmail(outcome.oldEmail),
                )
            }
            try {
                lifecycleEmailService.sendEmailChangedConfirmed(
                    to = outcome.oldEmail,
                    locale = outcome.userLocale.toLocale(),
                    oldEmail = outcome.oldEmail,
                    newEmail = outcome.newEmail,
                    changedAt = changedAt,
                                    // Аудит 2026-08-01: без аудитории сотруднику уходил клиентский шаблон.
                    audience = com.qleex.auth.StaffAudience.fromRole(user.role),
                )
            } catch (e: Exception) {
                log.warn("sendEmailChangedConfirmed-to-old failed for userId={}: {}", userId, e.message)
            }
            try {
                lifecycleEmailService.sendEmailChangedConfirmed(
                    to = outcome.newEmail,
                    locale = outcome.userLocale.toLocale(),
                    oldEmail = outcome.oldEmail,
                    newEmail = outcome.newEmail,
                    changedAt = changedAt,
                                    // Аудит 2026-08-01: без аудитории сотруднику уходил клиентский шаблон.
                    audience = com.qleex.auth.StaffAudience.fromRole(user.role),
                )
            } catch (e: Exception) {
                log.warn("sendEmailChangedConfirmed-to-new failed for userId={}: {}", userId, e.message)
            }
        }
        return ResponseEntity.ok(ApiResponse.success(EmailVerifyResponse(verified = true)))
    }

    // ── revert (public) ──────────────────────────────────────────────────────

    @GetMapping("/api/v1/public/email/revert", produces = [MediaType.TEXT_HTML_VALUE])
    fun revertPage(@RequestParam token: String): ResponseEntity<String> {
        // Two-step: GET renders confirm page, POST executes. Defeats mailbox-scanner
        // pre-fetch (Outlook ATP / Gmail Safe Links) consuming the single-use token.
        return when (val r = service.lookupRevert(token)) {
            is EmailManagementService.RevertLookup.Renderable -> htmlOk(renderConfirmPage(token, r.maskedNewEmail))
            EmailManagementService.RevertLookup.Expired -> htmlStatus(HttpStatus.GONE, renderExpiredPage())
            EmailManagementService.RevertLookup.Invalid -> htmlStatus(HttpStatus.BAD_REQUEST, renderInvalidPage())
        }
    }

    @PostMapping("/api/v1/public/email/revert")
    fun revertExecute(@RequestParam token: String): ResponseEntity<String> {
        val outcome = service.executeRevert(token)
        return when (outcome) {
            is EmailManagementService.RevertOutcome.Reverted -> {
                val revertedAt = clock.instant()
                try {
                    lifecycleEmailService.sendEmailReverted(
                        to = outcome.oldEmail,
                        locale = outcome.userLocale.toLocale(),
                        restoredEmail = outcome.oldEmail,
                        revertedAt = revertedAt,
                        // Аудит 2026-08-01: без аудитории сотруднику уходил клиентский шаблон.
                        audience = com.qleex.auth.StaffAudience.fromRole(outcome.userRole),
                    )
                } catch (e: Exception) {
                    log.warn("sendEmailReverted-to-old failed: {}", e.message)
                }
                try {
                    lifecycleEmailService.sendEmailReverted(
                        to = outcome.newEmail,
                        locale = outcome.userLocale.toLocale(),
                        restoredEmail = outcome.oldEmail,
                        revertedAt = revertedAt,
                                            // Аудит 2026-08-01: без аудитории сотруднику уходил клиентский шаблон.
                        audience = com.qleex.auth.StaffAudience.fromRole(outcome.userRole),
                    )
                } catch (e: Exception) {
                    log.warn("sendEmailReverted-to-new failed: {}", e.message)
                }
                htmlOk(renderRevertedPage())
            }
            EmailManagementService.RevertOutcome.Expired ->
                htmlStatus(HttpStatus.GONE, renderExpiredPage())
            EmailManagementService.RevertOutcome.Invalid ->
                htmlStatus(HttpStatus.BAD_REQUEST, renderInvalidPage())
        }
    }

    /**
     * M19 — Targeted CSP for the four HTML pages this controller emits. The
     * global `default-src 'none'; frame-ancestors 'none'` from SecurityConfig
     * is shaped for JSON APIs; it correctly blocks `<script>` here too, but
     * the inline `<style>` blocks would also be blocked without
     * `'unsafe-inline'` on style-src. This narrow per-response CSP allows the
     * inline stylesheet that the four templates require while keeping every
     * other directive locked down (no scripts, no fonts, no images beyond
     * self, no framing). Cache-Control private prevents shared-cache holdover
     * of the token-bearing confirm page.
     */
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

    // ── helpers ──────────────────────────────────────────────────────────────

    /**
     * Auth-required surfaces hit this. JwtAuthFilter normally rejects requests with
     * no Authorization header upstream (HTTP 401), so this branch is defence-in-depth
     * for misconfiguration / future test paths. Throws BadCredentialsException →
     * GlobalExceptionHandler maps to HTTP 401 (correct semantic for missing-token).
     */
    private fun requireBearerToken(request: HttpServletRequest): String {
        val header = request.getHeader("Authorization")
            ?: throw BadCredentialsException("Authorization header missing")
        val token = header.removePrefix("Bearer ").trim()
        if (token.isBlank()) throw BadCredentialsException("Bearer token missing")
        return token
    }

    /**
     * Audit-R2 — bounded inline retry for the security-critical revert
     * alert. Returns `true` if any attempt succeeded, `false` if all
     * three failed. Backoff schedule: 0, 2 s, 4 s — max 6 seconds added
     * to the change-confirm response on full failure.
     *
     * Not async: the user clicked "confirm change" and is waiting on
     * the HTTP response anyway; adding up to 6 seconds is preferable
     * to dropping the revert alert. The full retry-processor backed
     * architectural fix (persist delivery row + re-dispatch) is
     * tracked separately — this closes the most-common failure mode
     * (transient Postbox 5xx) without restructuring the lifecycle
     * send path.
     */
    private fun attemptAlertSendWithRetry(
        outcome: EmailManagementService.ChangeOutcome,
    ): Boolean {
        val maxAttempts = 3
        val backoffMs = longArrayOf(0L, 2_000L, 4_000L)
        for (attempt in 0 until maxAttempts) {
            if (backoffMs[attempt] > 0) {
                try { Thread.sleep(backoffMs[attempt]) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            try {
                lifecycleEmailService.sendEmailChangeAlert(
                    to = outcome.oldEmail,
                    locale = outcome.userLocale.toLocale(),
                    maskedNewEmail = service.maskEmail(outcome.newEmail),
                    revertUrl = appUrlProperties.clientUrl("/email/revert?token=${outcome.revertToken}"),
                    revertExpiresAt = outcome.revertExpiresAt,
                    // Аудит 2026-08-01: без аудитории сотруднику уходил клиентский шаблон.
                    audience = com.qleex.auth.StaffAudience.fromRole(outcome.userRole),
                )
                if (attempt > 0) {
                    log.warn(
                        "sendEmailChangeAlert recovered on attempt {} for maskedOldEmail={}",
                        attempt + 1, service.maskEmail(outcome.oldEmail),
                    )
                }
                return true
            } catch (e: Exception) {
                log.warn(
                    "sendEmailChangeAlert attempt {} of {} failed for maskedOldEmail={}: {}",
                    attempt + 1, maxAttempts, service.maskEmail(outcome.oldEmail), e.message,
                )
            }
        }
        return false
    }

    private fun renderConfirmPage(token: String, maskedNewEmail: String): String = """
        <!doctype html><html lang="ru"><head><meta charset="utf-8">
        <title>Отменить смену email · Qleex</title>
        <style>body{font-family:-apple-system,sans-serif;max-width:480px;margin:48px auto;padding:24px;color:#1A1625;background:#FAFAF8}
        button{background:#7C3AED;color:#fff;border:0;border-radius:12px;padding:14px 28px;font-size:15px;font-weight:600;cursor:pointer}
        h1{font-size:22px}p{color:#6B5F85}.email{font-weight:600;color:#7C3AED}</style></head><body>
        <h1>Отменить смену email?</h1>
        <p>Email на вашем аккаунте Qleex был изменён на <span class="email">${escapeAttr(maskedNewEmail)}</span>. Если это были не вы — нажмите кнопку, чтобы откатить изменение.</p>
        <form method="POST" action="/api/v1/public/email/revert?token=${escapeAttr(token)}">
          <button type="submit">Отменить смену</button>
        </form>
        </body></html>
        """.trimIndent()

    private fun renderExpiredPage(): String = """
        <!doctype html><html lang="ru"><head><meta charset="utf-8"><title>Срок отмены истёк · Qleex</title>
        <style>body{font-family:-apple-system,sans-serif;max-width:480px;margin:48px auto;padding:24px;color:#1A1625;background:#FAFAF8}h1{font-size:22px}p{color:#6B5F85}</style>
        </head><body><h1>Срок отмены истёк</h1>
        <p>24-часовое окно отмены закончилось. Email остаётся новым. Если это была ошибка — обратитесь в поддержку.</p>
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
        </head><body><h1>Смена email отменена</h1>
        <p>Email на вашем аккаунте Qleex остался прежним.</p>
        </body></html>
        """.trimIndent()

    /**
     * Defence-in-depth attribute escaping. The token alphabet is URL-safe-base64 +
     * dot — does not contain any of these characters today. Escapes the full set
     * (including `'`) so that if the token format ever changes (e.g. JWS), the
     * confirm page does not become an XSS surface.
     */
    private fun escapeAttr(s: String): String =
        s.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
}

// ── DTOs ───────────────────────────────────────────────────────────────────

data class EmailAddRequestDto(
    @field:NotBlank
    @field:Email
    @JsonDeserialize(using = NormalizedEmailDeserializer::class)
    val email: String,
)

/**
 * Stage 3 review H3 — distinct DTO for the change-* paths. The frontend
 * (`emailApi.requestChange`) has always posted `{ newEmail: "..." }` against
 * `change-request`, but the controller previously bound it to
 * `EmailAddRequestDto.email` — a latent 400 Bad Request that didn't manifest
 * because `EMAIL_MANAGEMENT_ENABLED` was OFF in prod. Fixed by introducing a
 * field-name-accurate DTO. Symmetric with PhoneChangeRequestDto.
 */
data class EmailChangeRequestDto(
    @field:NotBlank
    @field:Email
    @JsonDeserialize(using = NormalizedEmailDeserializer::class)
    val newEmail: String,
)

data class EmailAddVerifyDto(
    @field:NotBlank
    @field:Email
    @JsonDeserialize(using = NormalizedEmailDeserializer::class)
    val email: String,
    @field:NotBlank
    @field:Pattern(regexp = OTP_CODE_REGEX, message = OTP_CODE_MESSAGE)
    val code: String,
)

data class EmailChangeVerifyDto(
    @field:NotBlank
    @field:Email
    @JsonDeserialize(using = NormalizedEmailDeserializer::class)
    val newEmail: String,
    @field:NotBlank
    @field:Pattern(regexp = OTP_CODE_REGEX, message = OTP_CODE_MESSAGE)
    val code: String,
)

data class EmailRequestAck(val ttlSeconds: Long)

data class EmailVerifyResponse(val verified: Boolean)
