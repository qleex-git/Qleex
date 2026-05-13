package com.qleex.notifications.email

import com.qleex.auth.ReAuthService
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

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
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
    prefix = "app.email.management",
    name = ["enabled"],
    havingValue = "true",
)
class EmailManagementController(
    private val service: EmailManagementService,
    private val reAuthService: ReAuthService,
    private val lifecycleEmailService: LifecycleEmailService,
    private val managementProperties: EmailManagementProperties,
    private val publicAppUrl: AppUrlProvider,
) {
    private val log = LoggerFactory.getLogger(EmailManagementController::class.java)

    // ── add ──────────────────────────────────────────────────────────────────

    @PostMapping("/api/v1/app/me/email/add")
    fun add(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: EmailAddRequestDto,
    ): ResponseEntity<ApiResponse<EmailRequestAck>> {
        service.requestAdd(user, dto.email)
        return ResponseEntity.ok(
            ApiResponse.success(EmailRequestAck(ttlSeconds = managementProperties.otpTtlSeconds)),
        )
    }

    @PostMapping("/api/v1/app/me/email/verify-add")
    fun verifyAdd(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: EmailVerifyDto,
    ): ResponseEntity<ApiResponse<EmailVerifyResponse>> {
        service.verifyAdd(user, dto.email, dto.code)
        return ResponseEntity.ok(ApiResponse.success(EmailVerifyResponse(verified = true)))
    }

    // ── change ───────────────────────────────────────────────────────────────

    @PostMapping("/api/v1/app/me/email/change-request")
    fun changeRequest(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: EmailAddRequestDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<EmailRequestAck>> {
        // Step-up auth: recent JWT iat AND a fresh-OTP Redis marker (consumed atomically).
        val token = bearerToken(request) ?: throw NotFoundException("Missing bearer token")
        reAuthService.requireStepUp(token, user.id!!)
        service.requestChange(user, dto.email)
        return ResponseEntity.ok(
            ApiResponse.success(EmailRequestAck(ttlSeconds = managementProperties.otpTtlSeconds)),
        )
    }

    @PostMapping("/api/v1/app/me/email/change-confirm")
    fun changeConfirm(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: EmailVerifyDto,
        request: HttpServletRequest,
    ): ResponseEntity<ApiResponse<EmailVerifyResponse>> {
        val token = bearerToken(request) ?: throw NotFoundException("Missing bearer token")
        reAuthService.requireStepUp(token, user.id!!)

        val outcome = service.confirmChange(user, dto.email, dto.code)
        // Send alert (revert link) to OLD + final confirmation to BOTH addresses.
        // Run AFTER the transactional change-confirm commits so a Postbox blip
        // doesn't roll back the identity swap.
        try {
            lifecycleEmailService.sendEmailChangeAlert(
                to = outcome.oldEmail,
                locale = outcome.userLocale.toLocale(),
                maskedNewEmail = service.maskEmail(outcome.newEmail),
                revertUrl = "${publicAppUrl.publicBaseUrl()}/email/revert?token=${outcome.revertToken}",
                revertExpiresAt = outcome.revertExpiresAt,
            )
            lifecycleEmailService.sendEmailChangedConfirmed(
                to = outcome.oldEmail,
                locale = outcome.userLocale.toLocale(),
                oldEmail = outcome.oldEmail,
                newEmail = outcome.newEmail,
                changedAt = outcome.revertExpiresAt.minusSeconds(managementProperties.revertWindowHours * 3600),
            )
            lifecycleEmailService.sendEmailChangedConfirmed(
                to = outcome.newEmail,
                locale = outcome.userLocale.toLocale(),
                oldEmail = outcome.oldEmail,
                newEmail = outcome.newEmail,
                changedAt = outcome.revertExpiresAt.minusSeconds(managementProperties.revertWindowHours * 3600),
            )
        } catch (e: Exception) {
            log.warn("Failed to send change-alert/confirmation emails for userId={}: {}", user.id, e.message)
        }
        return ResponseEntity.ok(ApiResponse.success(EmailVerifyResponse(verified = true)))
    }

    // ── revert (public) ──────────────────────────────────────────────────────

    @GetMapping("/api/v1/public/email/revert", produces = [MediaType.TEXT_HTML_VALUE])
    fun revertPage(@RequestParam token: String): ResponseEntity<String> {
        // Two-step: GET renders confirm page, POST executes. Defeats mailbox-scanner
        // pre-fetch (Outlook ATP / Gmail Safe Links) consuming the single-use token.
        return when (val r = service.lookupRevert(token)) {
            is EmailManagementService.RevertLookup.Renderable -> ResponseEntity.ok(renderConfirmPage(token, r.maskedNewEmail))
            EmailManagementService.RevertLookup.Expired -> ResponseEntity.status(HttpStatus.GONE).body(renderExpiredPage())
            EmailManagementService.RevertLookup.Invalid -> ResponseEntity.status(HttpStatus.BAD_REQUEST).body(renderInvalidPage())
        }
    }

    @PostMapping("/api/v1/public/email/revert")
    fun revertExecute(@RequestParam token: String): ResponseEntity<String> {
        val outcome = service.executeRevert(token)
        return when (outcome) {
            is EmailManagementService.RevertOutcome.Reverted -> {
                try {
                    lifecycleEmailService.sendEmailReverted(
                        to = outcome.oldEmail,
                        locale = outcome.userLocale.toLocale(),
                        restoredEmail = outcome.oldEmail,
                        revertedAt = java.time.Instant.now(),
                    )
                    lifecycleEmailService.sendEmailReverted(
                        to = outcome.newEmail,
                        locale = outcome.userLocale.toLocale(),
                        restoredEmail = outcome.oldEmail,
                        revertedAt = java.time.Instant.now(),
                    )
                } catch (e: Exception) {
                    log.warn("Failed to send revert-confirmation emails: {}", e.message)
                }
                ResponseEntity.ok(renderRevertedPage())
            }
            EmailManagementService.RevertOutcome.Expired ->
                ResponseEntity.status(HttpStatus.GONE).body(renderExpiredPage())
            EmailManagementService.RevertOutcome.Invalid ->
                ResponseEntity.status(HttpStatus.BAD_REQUEST).body(renderInvalidPage())
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private fun bearerToken(request: HttpServletRequest): String? {
        val header = request.getHeader("Authorization") ?: return null
        return header.removePrefix("Bearer ").trim().takeIf { it.isNotBlank() }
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

    private fun escapeAttr(s: String): String =
        s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
}

// ── DTOs + thin port for app URL (kept here as PR-3 doesn't need its own file) ──

data class EmailAddRequestDto(
    @field:NotBlank
    @field:Email
    val email: String,
)

data class EmailVerifyDto(
    @field:NotBlank
    @field:Email
    val email: String,
    @field:NotBlank
    @field:Pattern(regexp = "\\d{6}", message = "OTP must be 6 digits")
    val code: String,
)

data class EmailRequestAck(val ttlSeconds: Long)

data class EmailVerifyResponse(val verified: Boolean)

/**
 * Tiny port for "what is our public base URL?" so the controller does not depend
 * on AppUrlProperties (which lives in a different module-ish package). Implemented
 * as a Spring bean below — `@Component` annotation discovers it automatically.
 */
interface AppUrlProvider {
    fun publicBaseUrl(): String
}

@org.springframework.stereotype.Component
class DefaultAppUrlProvider(
    @org.springframework.beans.factory.annotation.Value("\${app.urls.client:https://qleex.com}")
    private val clientUrl: String,
) : AppUrlProvider {
    override fun publicBaseUrl(): String = clientUrl
}
