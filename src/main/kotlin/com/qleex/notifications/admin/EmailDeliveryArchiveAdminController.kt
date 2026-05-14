package com.qleex.notifications.admin

import com.qleex.audit.AuditService
import com.qleex.common.response.ApiResponse
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.users.entity.User
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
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
) {
    private val log = LoggerFactory.getLogger(EmailDeliveryArchiveAdminController::class.java)

    @GetMapping("/{id}")
    fun get(
        @PathVariable id: UUID,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<EmailDeliveryArchiveDto>> {
        val delivery = archiveService.findById(id)
        auditAccess(actor, id, "metadata")
        return ResponseEntity.ok(ApiResponse.success(delivery.toArchiveDto()))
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
    ): ResponseEntity<String> {
        val delivery = archiveService.findById(id)
        auditAccess(actor, id, "preview_html")
        val body = delivery.htmlBody.orEmpty()
        // Sandbox CSP — embedded scripts in the persisted body cannot
        // execute in the operator's browser session, even if a future
        // templating regression leaks a raw `<script>` tag.
        // text/html; charset=UTF-8 — Cyrillic content in body would
        // otherwise render via the operator's browser default charset
        // (often Latin-1), turning Cyrillic bytes into mojibake.
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("text/html;charset=UTF-8"))
            .header("Content-Security-Policy", "sandbox")
            .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
            // X-Content-Type-Options: nosniff prevents an operator's
            // browser from second-guessing the text/html content-type
            // and falling back to script execution.
            .header("X-Content-Type-Options", "nosniff")
            .body(body)
    }

    private fun auditAccess(actor: User, deliveryId: UUID, accessType: String) {
        auditService.log(
            action = "EMAIL_DELIVERY_VIEWED",
            actorId = actor.id,
            entityType = "EMAIL_DELIVERY",
            entityId = deliveryId.toString(),
            metadata = "{\"accessType\":\"$accessType\"}",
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
 * PR-24 — DTO for the JSON metadata endpoint. Carries every column from
 * notification_deliveries except `user` (lazy LOB risk). Bodies included
 * inline so a single round-trip surfaces "what email arrived" — paginated
 * body retrieval is overkill for an investigative tool.
 */
data class EmailDeliveryArchiveDto(
    val id: UUID,
    val outboxEventId: UUID,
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

private fun NotificationDelivery.toArchiveDto(): EmailDeliveryArchiveDto = EmailDeliveryArchiveDto(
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
    htmlBody = this.htmlBody,
    plainBody = this.plainBody,
    textBody = this.textBody,
)
