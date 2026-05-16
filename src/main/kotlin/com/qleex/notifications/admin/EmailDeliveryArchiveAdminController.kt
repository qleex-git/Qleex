package com.qleex.notifications.admin

import com.qleex.audit.AuditService
import com.qleex.common.response.ApiResponse
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

/**
 * PR-24 §13.2 — email-version archive. Lets ops answer "what email did
 * user X receive at HH:MM" without DB queries. Reads from the
 * `notification_deliveries.html_body` / `plain_body` / `text_body` columns
 * that F47 already persists at first-send time for retry-replay support.
 *
 * Two endpoints, both read-only:
 *
 *   GET /api/v1/admin/email-deliveries/{id}
 *     JSON metadata + bodies wrapped in ApiResponse<EmailDeliveryArchiveDto>.
 *     Use this when scripting an investigation or pulling fields into a
 *     ticket.
 *
 *   GET /api/v1/admin/email-deliveries/{id}/preview.html
 *     Raw text/html of the persisted html_body. Use this when reviewing
 *     the rendered email visually in the operator's browser. Also adds
 *     `Content-Security-Policy: sandbox` so an embedded `<script>` from a
 *     compromised template can't execute in the operator's session — the
 *     persisted body is post-render but if a templating regression ever
 *     leaked a raw user-supplied script tag, opening the preview should
 *     not pwn the operator.
 *
 * Permissions: `VIEW_EMAIL_DELIVERIES` (read-only). Granted to SUPPORT,
 * ADMIN, SUPER_ADMIN. Both endpoints write a structured AuditEvent for
 * every access — the rendered body may carry recipient PII (booking
 * names, payment amounts) so PII-access auditing matters even on the
 * read path.
 *
 * Out of scope (deferred):
 *  - List / search / filter — the operator usually has the delivery_id
 *    from a webhook log or a Postbox dashboard. Bulk listing is a §13.3
 *    follow-up.
 *  - Re-send from archive — distinct mutation surface; not appropriate
 *    to bundle with the read-only viewer.
 */
@RestController
@RequestMapping("/api/v1/admin/email-deliveries")
@PreAuthorize("hasAuthority('PERM_VIEW_EMAIL_DELIVERIES')")
class EmailDeliveryArchiveAdminController(
    private val archiveService: EmailDeliveryArchiveService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(EmailDeliveryArchiveAdminController::class.java)

    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<EmailDeliveryArchiveDto>> {
        val delivery = archiveService.findById(id)
        auditAccess(actor, id, "metadata")
        // PR-24 review-fix MED-2: Cache-Control on the JSON metadata
        // endpoint too. Same PII surface as the preview endpoint
        // (htmlBody / plainBody / textBody included inline) — must not
        // be cached by the operator's browser or any HTTPS proxy.
        return ResponseEntity.ok()
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .body(ApiResponse.success(delivery.toArchiveDto()))
    }

    /**
     * PR-25 §13.3 — side-by-side delivery diff. Returns both rows in
     * one round-trip so the operator UI can render a unified or
     * side-by-side diff of `subject` / `htmlBody` / `plainBody` /
     * status / timestamps without two sequential `findById` calls.
     *
     * Why backend doesn't compute the visual diff itself: there's no
     * one-true diff format for emails (line-by-line for plain-text;
     * tag-aware for HTML; field-wise for metadata). The UI knows what
     * the operator's looking for (e.g. "what changed between attempt
     * 1 and attempt 2 of the same outbox event"); the backend stays a
     * thin transport layer.
     *
     * Same security model as `get`/`previewHtml`: VIEW_EMAIL_DELIVERIES
     * required, sensitive-template body redaction applies to BOTH
     * sides (operator can't bypass redaction by viewing an OTP row in
     * a diff alongside a non-sensitive row), every access audited with
     * BOTH ids in the metadata for forensic queries.
     *
     * Behaviour on missing rows: NotFoundException for either id →
     * 404 globally, audit MUST NOT fire (matches `get` semantics).
     * Lookup order is left-then-right; the 404 message identifies
     * which id was missing.
     */
    @GetMapping("/diff")
    fun diff(
        @RequestParam left: UUID,
        @RequestParam right: UUID,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<EmailDeliveryDiffDto>> {
        val leftDelivery = archiveService.findById(left)
        val rightDelivery = archiveService.findById(right)
        auditDiffAccess(actor, left, right)
        return ResponseEntity.ok()
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .body(
                ApiResponse.success(
                    EmailDeliveryDiffDto(
                        left = leftDelivery.toArchiveDto(),
                        right = rightDelivery.toArchiveDto(),
                    ),
                ),
            )
    }

    private fun auditDiffAccess(actor: User, leftId: UUID, rightId: UUID) {
        // PR-25 §13.3: audit row carries BOTH ids in metadata. entityId
        // is set to the LEFT id (single-value column) but the metadata
        // captures the full pair so a forensic query can find diffs
        // touching a specific delivery on either side via the metadata
        // JSONB column.
        auditService.log(
            action = "EMAIL_DELIVERY_DIFFED",
            actorId = actor.id,
            entityType = "EMAIL_DELIVERY",
            entityId = leftId.toString(),
            metadata = objectMapper.writeValueAsString(
                mapOf("leftId" to leftId.toString(), "rightId" to rightId.toString()),
            ),
        )
        log.info(
            "email-delivery-archive: actor={} diffed left={} right={}",
            actor.id, leftId, rightId,
        )
    }

    /**
     * Raw HTML body for in-browser visual preview. `text/html` content type
     * + sandbox CSP. The `.html` suffix on the path is a hint to operator
     * tooling (so `Save As...` defaults to a sensible filename); the actual
     * dispatch is by `produces = MediaType.TEXT_HTML_VALUE`.
     *
     * Returns 200 + empty body (rather than 404) when html_body is null
     * (SMS row, or an EMAIL row that was SKIPPED before render). The
     * empty-body convention prevents an operator from confusing
     * "delivery not found" (404) with "delivery exists but no html
     * persisted" (200 empty).
     */
    @GetMapping("/{id}/preview.html", produces = [MediaType.TEXT_HTML_VALUE])
    fun previewHtml(
        @PathVariable id: UUID,
        @AuthenticationPrincipal actor: User,
        servletResponse: HttpServletResponse,
    ): ResponseEntity<String> {
        val delivery = archiveService.findById(id)
        auditAccess(actor, id, "preview_html")
        // PR-24 review-fix MED-4: sensitive-template body redaction
        // applies to the preview endpoint too — same OTP impersonation
        // vector. Returns the redaction sentinel as the page body
        // instead of the live OTP-bearing HTML.
        val body = if (delivery.eventType.uppercase() in SENSITIVE_BODY_EVENT_TYPES) {
            "<p>$SENSITIVE_BODY_REDACTION</p>"
        } else {
            // PR-24 review-fix MED-5: redact unsubscribe / signed-link
            // tokens from the body before serving. Tokens are LIVE
            // secrets — a SUPPORT user could otherwise extract a
            // recipient's unsubscribe URL and POST it to suppress the
            // user's mail without consent. Audit captures who looked
            // but doesn't prevent the action.
            redactSensitiveTokens(delivery.htmlBody.orEmpty())
        }
        // PR-24 review-fix HIGH-2: SecurityConfig installs a global
        // `Content-Security-Policy: default-src 'none'; frame-ancestors
        // 'none'` via the Spring Security headers filter. Calling
        // `.header(...)` on ResponseEntity ADDS a second CSP header;
        // browsers then enforce the strictest interpretation across both,
        // and `sandbox` ends up as a non-governing policy. Using
        // `servletResponse.setHeader` REPLACES the existing header —
        // the preview endpoint's own CSP is the only one in the wire
        // response.
        //
        // Combined directive belt-and-braces: `sandbox` sandboxes the
        // origin in supporting browsers; `script-src 'none'` blocks all
        // scripts even on Safari (whose top-level sandbox CSP support is
        // historically spotty); `frame-ancestors 'none'` prevents iframe
        // embedding (clickjacking). `style-src 'unsafe-inline'` allows
        // the inlined-CSS that juice produces; `img-src data:` allows
        // small data-URI images that templates may embed.
        servletResponse.setHeader(
            "Content-Security-Policy",
            "sandbox; default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; img-src data:; frame-ancestors 'none'",
        )
        // text/html; charset=UTF-8 — Cyrillic content in body would
        // otherwise render via the operator's browser default charset
        // (often Latin-1), turning Cyrillic bytes into mojibake.
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
            // PR-24 review-fix LOW-2: `private` is redundant alongside
            // `no-store`; trim to the minimal form.
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            // X-Content-Type-Options: nosniff prevents an operator's
            // browser from second-guessing the text/html content-type
            // and falling back to script execution.
            .header("X-Content-Type-Options", "nosniff")
            .body(body)
    }

    /**
     * PR-24 review-fix MED-5: redact LIVE tokens from the persisted body
     * before exposing to operator UI. Two patterns:
     *
     *  - `?token=...` query parameter (UnsubscribeTokenService URLs).
     *    Replaces the value but keeps `token=` so the operator sees
     *    "[redacted]" instead of a usable token.
     *  - `Bearer <jwt>` headers if any template ever embeds them.
     *
     * Defense-in-depth — the persisted body shouldn't have headers
     * embedded today, but the regex catches the pattern proactively.
     */
    private fun redactSensitiveTokens(html: String): String =
        html.replace(Regex("([?&]token=)[^&\"'\\s<>]+"), "$1[redacted]")
            .replace(Regex("Bearer\\s+[A-Za-z0-9._-]+"), "Bearer [redacted]")

    private fun auditAccess(actor: User, deliveryId: UUID, accessType: String) {
        // PR-24 review-fix MED-1: ObjectMapper-based JSON construction
        // matches the PostboxSimulateController pattern from PR-23. The
        // hand-rolled `"{\"accessType\":\"$accessType\"}"` form had no
        // injection surface today (accessType is a literal at call sites)
        // but was the wrong house pattern — a future engineer adding a
        // third access type or interpolating user input here would
        // create an injection without warning.
        auditService.log(
            action = "EMAIL_DELIVERY_VIEWED",
            actorId = actor.id,
            entityType = "EMAIL_DELIVERY",
            entityId = deliveryId.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("accessType" to accessType)),
        )
        log.info(
            "email-delivery-archive: actor={} viewed deliveryId={} accessType={}",
            actor.id,
            deliveryId,
            accessType,
        )
    }
}

/**
 * PR-24 review-fix MED-4: event types whose body contains a LIVE secret
 * (OTP digits, magic-link tokens, password-reset codes) where exposing
 * the body to an operator creates an impersonation vector even with
 * audit logging in place. SUPPORT (and ADMIN) viewing these templates
 * sees a redaction sentinel instead of the full body — the metadata
 * (subject, recipient, status, timestamps) is preserved so support can
 * still answer "did the OTP go out at HH:MM" questions.
 *
 * Adding a new sensitive template? Add the eventType here AND verify
 * the issue-point has its own rate limiter that prevents brute-force.
 */
private val SENSITIVE_BODY_EVENT_TYPES: Set<String> = setOf(
    "OTP",
    "MAGIC_LINK",
    "EMAIL_ADD_VERIFY",
    "EMAIL_CHANGE_VERIFY",
    "PASSWORD_CHANGED", // contains password-reset CTA
)

private const val SENSITIVE_BODY_REDACTION = "[redacted — sensitive template; see metadata for non-body fields]"

/**
 * PR-25 §13.3 — paired DTO for the diff endpoint. Both sides go through
 * the same [toArchiveDto] mapping so sensitive-template body redaction
 * (PR-24 review-fix MED-4) applies uniformly — an operator can't bypass
 * redaction by diffing an OTP row against a non-sensitive row.
 *
 * The visual diff format is the operator UI's choice (line-based
 * unified, side-by-side, field-by-field). Backend only guarantees
 * a consistent DTO shape on both sides.
 */
data class EmailDeliveryDiffDto(
    val left: EmailDeliveryArchiveDto,
    val right: EmailDeliveryArchiveDto,
)

/**
 * PR-24 — DTO for the JSON metadata endpoint. Carries every column from
 * notification_deliveries except `user` (lazy LOB risk). Bodies included
 * inline so a single round-trip surfaces "what email arrived" — paginated
 * body retrieval is overkill for an investigative tool.
 */
data class EmailDeliveryArchiveDto(
    val id: UUID,
    val outboxEventId: UUID?,
    val userId: UUID?,
    val channel: NotificationChannel,
    val eventType: String,
    val recipient: String,
    val status: DeliveryStatus,
    val failureClass: FailureClass?,
    val errorMessage: String?,
    val providerMessageId: String?,
    val attempts: Int,
    val maxAttempts: Int,
    val nextRetryAt: Instant?,
    val createdAt: Instant,
    val sentAt: Instant?,
    val failedAt: Instant?,
    val subject: String?,
    val htmlBody: String?,
    val plainBody: String?,
    val textBody: String?,
)

private fun NotificationDelivery.toArchiveDto(): EmailDeliveryArchiveDto {
    // PR-24 review-fix MED-4: redact bodies for OTP / magic-link /
    // verify-link templates. Operator can still see subject / recipient /
    // status / timestamps to answer "did it go out at HH:MM" questions
    // without exposing live OTP digits that would enable impersonation
    // during the 5-min OTP window. Audit trail captures access either
    // way; this is the prevention layer alongside the post-hoc detection.
    val isSensitive = this.eventType.uppercase() in SENSITIVE_BODY_EVENT_TYPES
    return EmailDeliveryArchiveDto(
        id = this.id!!,
        outboxEventId = this.outboxEventId,
        userId = this.user.id,
        channel = this.channel,
        eventType = this.eventType,
        recipient = this.recipient,
        status = this.status,
        failureClass = this.failureClass,
        errorMessage = this.errorMessage,
        providerMessageId = this.providerMessageId,
        attempts = this.attempts,
        maxAttempts = this.maxAttempts,
        nextRetryAt = this.nextRetryAt,
        createdAt = this.createdAt,
        sentAt = this.sentAt,
        failedAt = this.failedAt,
        subject = this.subject,
        htmlBody = if (isSensitive && this.htmlBody != null) SENSITIVE_BODY_REDACTION else this.htmlBody,
        plainBody = if (isSensitive && this.plainBody != null) SENSITIVE_BODY_REDACTION else this.plainBody,
        textBody = if (isSensitive && this.textBody != null) SENSITIVE_BODY_REDACTION else this.textBody,
    )
}
