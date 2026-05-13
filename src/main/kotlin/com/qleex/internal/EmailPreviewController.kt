package com.qleex.internal

import com.qleex.notifications.content.EmailPreviewFixtures
import com.qleex.notifications.content.EmailTemplateRenderer
import com.qleex.users.enums.Language
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Admin-only email preview endpoints. Renders any of the 21 templates × 2 locales × applicable
 * roles using deterministic [EmailPreviewFixtures] seed data — same seeds the snapshot tests
 * use, so what you see in the browser matches what tests assert.
 *
 *   GET /api/v1/admin/email-preview/{template}?locale=ru&role=client
 *
 *  - `template`  — one of `EmailPreviewFixtures.ALL_TEMPLATES` (`booking-confirmed`, …).
 *  - `locale`    — `ru` (default) or `en`.
 *  - `role`      — `client` (default) or `master`. Only some templates branch on role.
 *
 *   GET /api/v1/admin/email-preview                  — index page listing every template × locale combo.
 *   GET /api/v1/admin/email-preview/{template}/text  — same render but the plain-text companion.
 *
 * Security: `@PreAuthorize("hasAuthority('STAFF')")` — Spring Security gates by ROLE, matching the
 * existing internal-controller pattern.
 */
@RestController
@RequestMapping("/api/v1/admin/email-preview")
class EmailPreviewController(
    private val renderer: EmailTemplateRenderer,
) {
    @GetMapping(produces = [MediaType.TEXT_HTML_VALUE])
    @PreAuthorize("hasAuthority('STAFF')")
    fun index(): ResponseEntity<String> {
        val rows = EmailPreviewFixtures.ALL_TEMPLATES.joinToString("") { tpl ->
            """
            <li><strong>$tpl</strong>
              <a href="/api/v1/admin/email-preview/$tpl?locale=ru&role=client">ru/client</a> ·
              <a href="/api/v1/admin/email-preview/$tpl?locale=ru&role=master">ru/master</a> ·
              <a href="/api/v1/admin/email-preview/$tpl?locale=en&role=client">en/client</a> ·
              <a href="/api/v1/admin/email-preview/$tpl/text?locale=ru&role=client">text</a>
            </li>
            """.trimIndent()
        }
        val html = """
        <!doctype html><html lang="en"><head><meta charset="utf-8">
        <title>Email previews · Qleex</title>
        <style>body{font-family:-apple-system,sans-serif;max-width:720px;margin:32px auto;padding:24px;color:#1A1625;background:#FAFAF8}
        h1{font-size:22px}li{margin:8px 0}a{color:#7C3AED;text-decoration:none;margin-right:8px}a:hover{text-decoration:underline}</style>
        </head><body><h1>Email previews · Qleex</h1>
        <p>21 template × {ru,en} × {client,master,…} combinations. Same fixtures power the snapshot suite — what you see here matches the diff a CI run produces.</p>
        <ul>$rows</ul>
        </body></html>
        """.trimIndent()
        return ResponseEntity.ok(html)
    }

    @GetMapping("/{template}", produces = [MediaType.TEXT_HTML_VALUE])
    @PreAuthorize("hasAuthority('STAFF')")
    fun renderHtml(
        @PathVariable template: String,
        @RequestParam(defaultValue = "ru") locale: String,
        @RequestParam(defaultValue = "client") role: String,
        @RequestParam(name = "paymentsEnabled", required = false) paymentsEnabled: Boolean?,
    ): ResponseEntity<String> {
        val rendered = render(template, locale, role, paymentsEnabled)
        return ResponseEntity.ok(rendered.htmlBody)
    }

    @GetMapping("/{template}/text", produces = [MediaType.TEXT_PLAIN_VALUE])
    @PreAuthorize("hasAuthority('STAFF')")
    fun renderText(
        @PathVariable template: String,
        @RequestParam(defaultValue = "ru") locale: String,
        @RequestParam(defaultValue = "client") role: String,
        @RequestParam(name = "paymentsEnabled", required = false) paymentsEnabled: Boolean?,
    ): ResponseEntity<String> {
        val rendered = render(template, locale, role, paymentsEnabled)
        return ResponseEntity.ok(rendered.plainBody)
    }

    /**
     * Per `docs/plans/email-system.md` §13.5 — accept `paymentsEnabled` so QA can
     * preview both ON/OFF branches of booking-{created,confirmed,completed} without
     * flipping the global PaymentsFeatureFlag. When the param is absent the model
     * inherits whatever paymentsEnabled key the seed produces (typically null →
     * th:if false → onsite branch renders).
     */
    private fun render(template: String, localeStr: String, role: String, paymentsEnabled: Boolean?) = renderer.render(
        EmailTemplateRenderer.RenderInput(
            template = template,
            locale = Language.fromTag(localeStr).toLocale(),
            deliveryId = EmailPreviewFixtures.FIXED_DELIVERY_ID,
            unsubscribeUrl = "https://qleex.com/api/v1/public/notifications/unsubscribe?token=preview-token",
            model = EmailPreviewFixtures.seedModel(template, Language.fromTag(localeStr).toLocale(), role.uppercase())
                .let { base ->
                    if (paymentsEnabled != null) base + ("paymentsEnabled" to paymentsEnabled) else base
                },
        ),
    )

    @Suppress("unused")
    private val ignoredId: UUID = EmailPreviewFixtures.FIXED_DELIVERY_ID
}
