package com.qleex.notifications.admin

import com.qleex.audit.AuditService
import com.qleex.common.response.ApiResponse
import com.qleex.notifications.contact.PiiMasker
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.users.entity.User
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * PR-26 §13.7 — operator-initiated send-from-template tool. Lets an
 * operator pick any registered MJML template, supply a custom JSON model,
 * and dispatch a real email to a real user. Use cases:
 *
 *  - Resend a missed booking confirmation when the user reports they
 *    didn't receive the original.
 *  - Send custom aftercare instructions to a user whose master forgot.
 *  - Manual incident notification ("we had an outage 14:00–14:30, your
 *    booking is unaffected") to a small targeted user list.
 *
 * Why a separate controller from [EmailDeliveryArchiveAdminController]:
 *  - Distinct mutation surface (sends real email vs read-only archive
 *    access) deserves a distinct permission gate.
 *  - Archive controller carries `VIEW_EMAIL_DELIVERIES` for SUPPORT+; this
 *    controller carries `SEND_AD_HOC_EMAIL` for ADMIN+ only. Mixing the
 *    two on one class would force a method-level @PreAuthorize per
 *    handler and lose the class-level gate's clarity.
 *
 * Security model:
 *  - PERM_SEND_AD_HOC_EMAIL (ADMIN+ only — NOT SUPPORT). The "any
 *    template + any model + any user" surface is too broad for first-
 *    line agents even with audit logging.
 *  - Listed in [com.qleex.security.Permission.DANGEROUS_PERMISSIONS] so
 *    `StaffEndpointSecurityTest` enforces a `reason` field on the
 *    request DTO at PR time.
 *  - Every send (success OR failure) writes an `EMAIL_AD_HOC_SENT`
 *    audit row with: actor, recipient userId, recipient email masked,
 *    templateId, deliveryId, status, model-key count (cardinality
 *    only — never the values, which can be PII), operator reason.
 *
 * Reuses the standard delivery pipeline:
 *  - Per-template kill-switch — flagged-off templates short-circuit.
 *  - Account-level suppression list — suppressed addresses don't get
 *    ad-hoc-bypassed (operator can't unsuppress by sending from this
 *    tool).
 *  - ANALYTICS consent gate — TRACKED vs UNTRACKED config-set picked
 *    per recipient consent; bypassing this would violate Invariant 1.
 *  - Eight compliance headers via [com.qleex.notifications.content.EmailTemplateRenderer].
 */
@RestController
@RequestMapping("/api/v1/admin/email-deliveries")
@PreAuthorize("hasAuthority('PERM_SEND_AD_HOC_EMAIL')")
class EmailAdHocSendController(
    private val sendService: EmailAdHocSendService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
) {
    private val log = LoggerFactory.getLogger(EmailAdHocSendController::class.java)

    @PostMapping("/send-from-template")
    fun sendFromTemplate(
        @Valid @RequestBody request: SendFromTemplateRequest,
        @AuthenticationPrincipal actor: User,
    ): ResponseEntity<ApiResponse<SendFromTemplateResponse>> {
        // Send synchronously. If the renderer / provider throws, the
        // GlobalExceptionHandler maps to 5xx — audit MUST NOT fire on
        // partial failure (mirrors PR-25 atomicity rule for the diff
        // endpoint: a missing audit row is better than a misleading
        // success entry in the trail).
        val outcome = sendService.sendFromTemplate(
            templateId = request.templateId,
            recipientUserId = request.recipientUserId,
            model = request.model,
            localeOverride = EmailAdHocSendService.parseLocaleOrNull(request.locale),
        )

        val status = when (outcome.result) {
            is DeliveryResult.Sent -> "SENT"
            is DeliveryResult.Failed -> "FAILED"
        }
        val failureReason = (outcome.result as? DeliveryResult.Failed)?.message

        // Audit AFTER send so the row reflects the real outcome (not just
        // "the operator tried"). Reason is the operator's justification
        // per the DANGEROUS_PERMISSIONS contract — captured on the audit
        // row's dedicated `reason` column for forensic queries.
        //
        // Metadata carries CARDINALITY of the model (modelKeyCount), NOT
        // the model values — model values are operator-controlled JSON
        // that frequently includes PII (recipient name, booking details,
        // payment amounts) which we deliberately keep out of the audit
        // trail. The operator can correlate the deliveryId back to the
        // notification_deliveries.html_body via the archive endpoint
        // (PR-24) when post-hoc forensics need the actual content.
        //
        // PR-26 review-fix LOW-2: entityType is `EMAIL_AD_HOC_DELIVERY` to
        // signal the entityId is NOT a FK into notification_deliveries —
        // ad-hoc sends do not persist a delivery row by design (matches
        // FeePromotionExpiryScheduler). Distinguishing the type from the
        // event-driven `EMAIL_DELIVERY` audits prevents an ops engineer
        // from running a forensic JOIN that returns zero rows because
        // the FK target doesn't exist.
        //
        // PR-26 review-fix MED-3: wrap audit in try-catch. AuditService.log
        // calls publisher.publishEvent which is sync-to-publisher; a
        // listener bug (OOM, thread pool full, etc.) would propagate as
        // 500 with the email already sent — turning a successful operator
        // action into a misleading failure response. Audit failure is
        // surfaced as ERROR log so it pages on alert without lying to
        // the operator about whether the send happened.
        try {
            auditService.log(
                action = "EMAIL_AD_HOC_SENT",
                actorId = actor.id,
                entityType = "EMAIL_AD_HOC_DELIVERY",
                entityId = outcome.deliveryId.toString(),
                metadata = objectMapper.writeValueAsString(
                    buildMap {
                        put("templateId", request.templateId)
                        put("recipientUserId", request.recipientUserId.toString())
                        // PII masking on the audit row: full email never lands
                        // in metadata. Operator can correlate via deliveryId →
                        // notification_deliveries.recipient if forensic deep-
                        // dive needs the unmasked address (gated through a
                        // separate audit row by VIEW_EMAIL_DELIVERIES).
                        put("recipientEmailMasked", PiiMasker.maskEmail(outcome.recipientEmail))
                        put("status", status)
                        put("modelKeyCount", request.model.size)
                        if (failureReason != null) put("failureReason", failureReason)
                        put("locale", outcome.resolvedLocale.toLanguageTag())
                    },
                ),
                reason = request.reason,
            )
        } catch (ex: Exception) {
            log.error(
                "email.ad_hoc: AUDIT WRITE FAILED for deliveryId={} actor={} template={} — email was sent " +
                    "but audit row is missing; investigate immediately",
                outcome.deliveryId,
                actor.id,
                request.templateId,
                ex,
            )
        }

        // WARN-level log — every ad-hoc send is operator-elevated mutation
        // worth surfacing in the operator's log feed alongside the audit
        // table. Same shape as PostboxSimulateController.warn line.
        log.warn(
            "email.ad_hoc: actor={} sent template={} to userId={} (deliveryId={}, status={})",
            actor.id,
            request.templateId,
            request.recipientUserId,
            outcome.deliveryId,
            status,
        )

        return ResponseEntity.ok()
            // PII surface in the response body (failure reason can echo
            // recipient address fragments through provider error
            // messages); apply the same Cache-Control hygiene as the
            // archive endpoints from PR-24.
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .body(
                ApiResponse.success(
                    SendFromTemplateResponse(
                        deliveryId = outcome.deliveryId,
                        status = status,
                        failureReason = failureReason,
                    ),
                ),
            )
    }
}

/**
 * PR-26 §13.7 send-from-template request body.
 *
 *  - `templateId` — bare MJML template name (`booking-confirmed`,
 *    `aftercare-instructions`, …). No path traversal possible because the
 *    renderer prefixes `email/` and resolves through the template engine,
 *    not the filesystem; an unknown template name throws a Thymeleaf
 *    parse error from the renderer.
 *  - `recipientUserId` — must be a UUID matching an existing user.
 *  - `model` — operator-supplied template variables. Spring/Jackson
 *    deserialises the JSON tree into `Map<String, Any?>` (nested objects
 *    become `Map<String, Any?>`, arrays `List<Any?>`, primitives boxed).
 *    Thymeleaf's default `[[${var}]]` substitution HTML-escapes string
 *    values, so model values from operator JSON are XSS-safe in the
 *    rendered output. Model values can still contain PII — keep them
 *    out of the audit trail (cardinality only on the audit row).
 *  - `locale` — optional override (`ru` / `en`). Defaults to recipient's
 *    `preferredLanguage`. Constrained to a small alphanumeric/dash form
 *    to keep clearly-malformed input out of the renderer; semantic
 *    parsing happens in `EmailAdHocSendService.parseLocaleOrNull`.
 *  - `reason` — operator justification per the DANGEROUS_PERMISSIONS
 *    contract. Captured on the audit row.
 */
data class SendFromTemplateRequest(
    // PR-26 review-fix HIGH-1 / MED-5: bound length + character set on
    // templateId. Without a bound, an unusually long string reaches
    // emailMessageSource.getMessage where it would land in MessageSource
    // logs / SpringTemplateEngine cache keys. Alphanumeric + hyphen
    // matches the MJML filename convention (`booking-confirmed`,
    // `aftercare-instructions`). Max 80 chars — generous compared to
    // every existing template (longest is `abandoned-booking-recovery`
    // at 26 chars).
    @field:NotBlank
    @field:Pattern(
        regexp = "^[a-z0-9-]{1,80}$",
        message = "templateId must match MJML filename convention (lower-case alphanumeric + hyphen, ≤80 chars)",
    )
    val templateId: String,
    val recipientUserId: UUID,
    // M12 — cap key count on the ad-hoc template model. Without a bound, a
    // compromised ADMIN session can post a JSON body with 100k keys, forcing
    // Jackson to allocate a same-size LinkedHashMap and the template renderer
    // to iterate it. Endpoint requires PERM_SEND_AD_HOC_EMAIL so the abuse
    // path is narrow, but the cap is defence-in-depth + makes a runaway
    // template author surface as 400 rather than a slow OOM.
    @field:jakarta.validation.constraints.Size(max = 50)
    val model: Map<String, Any?> = emptyMap(),
    @field:Pattern(
        regexp = "^[a-zA-Z]{2,3}(-[A-Za-z0-9]{1,8})*$",
        message = "locale must look like 'ru' or 'ru-RU'",
    )
    val locale: String? = null,
    @field:jakarta.validation.constraints.Size(max = 500)
    val reason: String? = null,
)

data class SendFromTemplateResponse(
    val deliveryId: UUID,
    val status: String,
    val failureReason: String?,
)
