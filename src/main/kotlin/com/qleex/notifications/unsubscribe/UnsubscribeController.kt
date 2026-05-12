package com.qleex.notifications.unsubscribe

import com.qleex.notifications.unsubscribe.UnsubscribeTokenService.VerifyResult
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * RFC 8058 one-click unsubscribe endpoint. Public, no Spring Security auth — the token IS the
 * authentication.
 *
 *   GET  /api/v1/public/notifications/unsubscribe?token=...
 *        → renders a tiny localised confirmation page with a single one-click button.
 *
 *   POST /api/v1/public/notifications/unsubscribe?token=...
 *        → idempotent: applies the opt-out + audits. Returns 200 OK with a small HTML body
 *          confirming the result. Postbox's `List-Unsubscribe-Post: List-Unsubscribe=One-Click`
 *          dispatcher on the recipient mail client (Gmail / Yandex Mail / Apple Mail) fires
 *          this directly without rendering the GET page.
 *
 * 48-hour SLA from RFC 8058: this controller honours every valid POST synchronously, well
 * inside the window. Audit metadata captures `source=button` (POST from the rendered GET
 * page) vs `source=mailbox-one-click` (POST direct from the mailbox UI) so ops can distinguish
 * in dashboards.
 */
@RestController
@RequestMapping("/api/v1/public/notifications/unsubscribe")
class UnsubscribeController(
    private val tokenService: UnsubscribeTokenService,
    private val unsubscribeService: UnsubscribeService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(UnsubscribeController::class.java)

    @GetMapping(produces = [MediaType.TEXT_HTML_VALUE])
    fun renderConfirmation(@RequestParam("token") token: String): ResponseEntity<String> {
        return when (val r = tokenService.verify(token)) {
            is VerifyResult.Valid -> {
                meterRegistry.counter("notification.email.unsubscribe", "outcome", "page_rendered").increment()
                ResponseEntity.ok(renderPage(token, r.category.name))
            }
            else -> {
                meterRegistry.counter("notification.email.unsubscribe", "outcome", "page_rejected", "reason", r.javaClass.simpleName).increment()
                ResponseEntity.status(HttpStatus.BAD_REQUEST).body(renderRejection(r))
            }
        }
    }

    @PostMapping
    fun handlePost(
        @RequestParam("token") token: String,
        @RequestParam("source", required = false, defaultValue = "mailbox-one-click") source: String,
    ): ResponseEntity<String> {
        return when (val r = tokenService.verify(token)) {
            is VerifyResult.Valid -> {
                val applied = unsubscribeService.applyOptOut(r.userId, r.category, source = source)
                meterRegistry.counter(
                    "notification.email.unsubscribe",
                    "outcome", if (applied) "applied" else "already_applied",
                    "source", source,
                    "category", r.category.name,
                ).increment()
                ResponseEntity.ok("<!doctype html><html><body><p>Готово · You're unsubscribed.</p></body></html>")
            }
            VerifyResult.Tampered -> {
                log.warn("Unsubscribe POST: tampered token (truncated): {}", token.take(16))
                meterRegistry.counter("notification.email.unsubscribe", "outcome", "rejected", "reason", "tampered").increment()
                ResponseEntity.status(HttpStatus.BAD_REQUEST).body(renderRejection(r))
            }
            VerifyResult.Expired -> {
                meterRegistry.counter("notification.email.unsubscribe", "outcome", "rejected", "reason", "expired").increment()
                ResponseEntity.status(HttpStatus.BAD_REQUEST).body(renderRejection(r))
            }
            VerifyResult.Malformed -> {
                meterRegistry.counter("notification.email.unsubscribe", "outcome", "rejected", "reason", "malformed").increment()
                ResponseEntity.status(HttpStatus.BAD_REQUEST).body(renderRejection(r))
            }
        }
    }

    private fun renderPage(token: String, category: String): String =
        """
        <!doctype html><html lang="ru"><head><meta charset="utf-8">
        <title>Отписаться · Qleex</title>
        <style>body{font-family:-apple-system,sans-serif;max-width:480px;margin:48px auto;padding:24px;color:#1A1625;background:#FAFAF8}
        button{background:#7C3AED;color:#fff;border:0;border-radius:12px;padding:14px 28px;font-size:15px;font-weight:600;cursor:pointer}
        h1{font-size:22px}p{color:#6B5F85}</style></head><body>
        <h1>Отписаться от писем категории $category?</h1>
        <p>Нажмите кнопку, чтобы перестать получать эти письма. Транзакционные сообщения о бронированиях продолжат приходить.</p>
        <form method="POST" action="/api/v1/public/notifications/unsubscribe?token=${escapeAttr(token)}&source=button">
          <button type="submit">Отписаться</button>
        </form>
        </body></html>
        """.trimIndent()

    private fun renderRejection(r: VerifyResult): String {
        val reason = when (r) {
            VerifyResult.Expired -> "Ссылка истекла. Попросите новую через настройки уведомлений в приложении."
            VerifyResult.Tampered -> "Ссылка изменена. Откройте уведомления в приложении и отпишитесь там."
            VerifyResult.Malformed -> "Ссылка повреждена."
            else -> "Ссылка не подтверждена."
        }
        return """
        <!doctype html><html lang="ru"><head><meta charset="utf-8">
        <title>Ссылка недействительна · Qleex</title>
        <style>body{font-family:-apple-system,sans-serif;max-width:480px;margin:48px auto;padding:24px;color:#1A1625;background:#FAFAF8}
        h1{font-size:22px}p{color:#6B5F85}</style></head><body>
        <h1>Не получилось отписаться</h1>
        <p>$reason</p>
        </body></html>
            """.trimIndent()
    }

    private fun escapeAttr(s: String): String =
        s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
}
