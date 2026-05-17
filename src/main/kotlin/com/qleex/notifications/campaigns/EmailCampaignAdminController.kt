package com.qleex.notifications.campaigns

import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ApiResponse
import com.qleex.common.response.ErrorCode
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * PR-§11.5 B1 — admin CRUD for email-campaign drafts.
 *
 * **Master flag** `app.email.campaigns.enabled` (default `false`):
 *  - When OFF: every endpoint returns 404 NOT_FOUND. The dedicated
 *    [campaignsProperties] check at method entry mirrors the
 *    PHONE_AUTH_ENABLED pattern (controller-level gate, not
 *    @Profile-based).
 *
 * **Permission gate** `PERM_MANAGE_EMAIL_CAMPAIGNS`:
 *  - ADMIN + SUPER_ADMIN only. SUPPORT explicitly NOT granted — campaign
 *    sends reach 10k+ recipients per click; first-line support shouldn't
 *    have that blast radius. See [com.qleex.security.RolePermissions].
 *
 * Scope (B1):
 *  - POST   /            create DRAFT
 *  - GET    /            list (with status filter)
 *  - GET    /{id}        single
 *  - PATCH  /{id}        update DRAFT
 *  - DELETE /{id}        delete DRAFT
 *
 * Out of scope here (lands in B2/B3):
 *  - /preview            (B2 — audience query)
 *  - /schedule, /cancel  (B3 — scheduler integration)
 *  - /pause, /resume     (B3 — operator runtime control)
 */
@RestController
@RequestMapping("/api/v1/admin/email-campaigns")
@PreAuthorize("hasAuthority('PERM_MANAGE_EMAIL_CAMPAIGNS')")
class EmailCampaignAdminController(
    private val service: EmailCampaignService,
    private val actorEmailResolver: CampaignActorEmailResolver,
    private val audienceQueryService: AudienceQueryService,
    private val campaignsProperties: EmailCampaignsProperties,
) {

    private fun requireFeatureEnabled() {
        if (!campaignsProperties.enabled) {
            // Mirror PHONE_AUTH_ENABLED ship-dark posture: pretend the
            // controller doesn't exist when the master flag is off.
            // Throwing NotFoundException routes through GlobalExceptionHandler
            // → 404 NOT_FOUND, no leak of the disabled-feature shape.
            throw NotFoundException("Not found", ErrorCode.NOT_FOUND)
        }
    }

    @PostMapping
    fun create(
        @AuthenticationPrincipal actor: User,
        @Valid @RequestBody request: CreateEmailCampaignRequest,
    ): ResponseEntity<ApiResponse<EmailCampaignDto>> {
        requireFeatureEnabled()
        val campaign = service.create(request, actor, actorEmailResolver.resolve(actor))
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(EmailCampaignDto.from(campaign)))
    }

    @GetMapping
    fun list(
        @AuthenticationPrincipal actor: User,
        @RequestParam(required = false) status: EmailCampaignStatus?,
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(defaultValue = "20") size: Int,
    ): ResponseEntity<ApiResponse<List<EmailCampaignDto>>> {
        requireFeatureEnabled()
        // Capped page size — list endpoint must not let an admin pull 10k
        // campaign rows in one go.
        val effectiveSize = size.coerceIn(1, 100)
        val pageable = PageRequest.of(page.coerceAtLeast(0), effectiveSize, Sort.by(Sort.Direction.DESC, "createdAt"))
        val resultPage = service.list(status, pageable)
        return ResponseEntity.ok(ApiResponse.success(resultPage.content.map(EmailCampaignDto::from)))
    }

    @GetMapping("/{id}")
    fun get(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<EmailCampaignDto>> {
        requireFeatureEnabled()
        val campaign = service.get(id)
        return ResponseEntity.ok(ApiResponse.success(EmailCampaignDto.from(campaign)))
    }

    @PatchMapping("/{id}")
    fun update(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
        @Valid @RequestBody request: UpdateEmailCampaignRequest,
    ): ResponseEntity<ApiResponse<EmailCampaignDto>> {
        requireFeatureEnabled()
        val campaign = service.update(id, request, actor)
        return ResponseEntity.ok(ApiResponse.success(EmailCampaignDto.from(campaign)))
    }

    @DeleteMapping("/{id}")
    fun delete(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        requireFeatureEnabled()
        service.delete(id, actor)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    /**
     * PR-§11.5 B3 — DRAFT → SCHEDULED. Inside a SERIALIZABLE TX,
     * resolve the audience, INSERT pending send rows, flip status. Per-
     * IP rate-limited 5/hour by [RateLimitFilter]: bulk-INSERT of up to
     * 10k rows + audit row is expensive; one admin shouldn't be able to
     * spam it.
     */
    @PostMapping("/{id}/schedule")
    fun schedule(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
        @Valid @RequestBody request: ScheduleCampaignRequest,
    ): ResponseEntity<ApiResponse<EmailCampaignDto>> {
        requireFeatureEnabled()
        val campaign = service.schedule(id, request.scheduledAt, request.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(EmailCampaignDto.from(campaign)))
    }

    /**
     * V56 two-operator review — APPROVE a DRAFT campaign.
     *
     * Operator B (the approver) signs off after walking through the
     * 10-point content-review checklist
     * (`docs/runbooks/email-campaigns-content-review.md`). The approver
     * must NOT be the campaign's creator (409
     * `EMAIL_CAMPAIGN_SELF_APPROVAL_FORBIDDEN` enforces it).
     *
     * After /approve succeeds, /schedule is unlocked. Until /approve
     * is called, /schedule returns 409 `EMAIL_CAMPAIGN_NOT_APPROVED`.
     */
    @PostMapping("/{id}/approve")
    fun approve(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
        @Valid @RequestBody request: CampaignTransitionRequest,
    ): ResponseEntity<ApiResponse<EmailCampaignDto>> {
        requireFeatureEnabled()
        val campaign = service.approve(id, request.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(EmailCampaignDto.from(campaign)))
    }

    /**
     * V56 two-operator review — REJECT a DRAFT campaign and ask for
     * fixes. Clears any prior approval; the campaign stays in DRAFT
     * with the rejection notes recorded for the author to address.
     */
    @PostMapping("/{id}/reject")
    fun reject(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
        @Valid @RequestBody request: CampaignTransitionRequest,
    ): ResponseEntity<ApiResponse<EmailCampaignDto>> {
        requireFeatureEnabled()
        val campaign = service.reject(id, request.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(EmailCampaignDto.from(campaign)))
    }

    /**
     * PR-§11.5 B3 — soft-cancel a campaign. Allowed from DRAFT /
     * SCHEDULED / RUNNING / PAUSED. PENDING send rows are NOT deleted;
     * the worker treats CANCELLED as a hard-stop. Request body carries
     * a mandatory `reason` (MANAGE_EMAIL_CAMPAIGNS is dangerous-write).
     */
    @PostMapping("/{id}/cancel")
    fun cancel(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
        @Valid @RequestBody request: CampaignTransitionRequest,
    ): ResponseEntity<ApiResponse<EmailCampaignDto>> {
        requireFeatureEnabled()
        val campaign = service.cancel(id, request.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(EmailCampaignDto.from(campaign)))
    }

    /**
     * PR-§11.5 B3 — pause an in-flight or scheduled campaign. Worker
     * halts further sends but does not abandon in-flight provider calls.
     */
    @PostMapping("/{id}/pause")
    fun pause(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
        @Valid @RequestBody request: CampaignTransitionRequest,
    ): ResponseEntity<ApiResponse<EmailCampaignDto>> {
        requireFeatureEnabled()
        val campaign = service.pause(id, request.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(EmailCampaignDto.from(campaign)))
    }

    /**
     * PR-§11.5 B3 — resume a paused campaign. Returns to SCHEDULED so
     * the worker picks it up; original audience snapshot is preserved.
     */
    @PostMapping("/{id}/resume")
    fun resume(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
        @Valid @RequestBody request: CampaignTransitionRequest,
    ): ResponseEntity<ApiResponse<EmailCampaignDto>> {
        requireFeatureEnabled()
        val campaign = service.resume(id, request.reason, actor)
        return ResponseEntity.ok(ApiResponse.success(EmailCampaignDto.from(campaign)))
    }

    /**
     * PR-§11.5 B2 — preview the eligible audience for a campaign's
     * current `audienceFilter` without sending or even scheduling. Read-
     * only — campaign state is not mutated. Useful for refining filters
     * before /schedule (B3) which will refuse 422 if size > cap.
     *
     * Returns 200 with [AudiencePreviewDto] even when size > cap;
     * `capWarning=true` flags the condition. /preview never refuses,
     * /schedule will.
     *
     * Per-IP rate-limited to 30/min by [RateLimitFilter]: a misconfigured
     * filter that scans the whole user table shouldn't let one admin
     * console DoS the audience-query path.
     */
    @PostMapping("/{id}/preview")
    fun preview(
        @AuthenticationPrincipal actor: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<AudiencePreviewDto>> {
        requireFeatureEnabled()
        val campaign = service.get(id)
        val spec = service.parseAudienceSpec(campaign.audienceFilter)
        val size = audienceQueryService.count(spec)
        val sample = audienceQueryService.sampleMaskedEmails(spec, limit = 10)
        val cap = campaignsProperties.audienceCap
        return ResponseEntity.ok(
            ApiResponse.success(
                AudiencePreviewDto(
                    audienceSize = size,
                    sampleMaskedEmails = sample,
                    capWarning = size > cap,
                    cap = cap,
                ),
            ),
        )
    }
}
