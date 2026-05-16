package com.qleex.notifications.campaigns

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.users.entity.User
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * PR-§11.5 B1 — admin CRUD for email-campaign drafts.
 *
 * Scope is intentionally narrow: create / read / list / update / delete
 * on DRAFT campaigns. Scheduling, audience resolution, sending — B2 + B3.
 *
 * Invariants enforced here:
 *  1. **body sanitisation on write** — both create and update route
 *     `bodyHtml` through [CampaignBodySanitizer]. Storage only ever holds
 *     the cleaned form. Defence-in-depth: render path also uses
 *     `th:utext` (B3) on the already-sanitised column.
 *  2. **mutate only DRAFT** — once a campaign transitions to SCHEDULED+
 *     it becomes immutable from the API perspective. Status changes
 *     happen via dedicated /schedule, /cancel, /pause, /resume endpoints
 *     (B3) that enforce their own transition rules.
 *  3. **createdBy snapshot** — denormalised email + role at creation time
 *     so audit trail survives the admin's eventual departure (FK SET NULL).
 *  4. **idempotency-key dedup** — caller can pass `idempotencyKey` to
 *     guard against admin double-click on the "create" form.
 *  5. **audience-filter validation** — accepted as opaque JSON in B1;
 *     parsed as a JsonNode to confirm well-formed. Semantic validation
 *     (which fields are valid filters) happens in B2 via `AudienceSpec`.
 *
 * No security gate here — the master flag `app.email.campaigns.enabled`
 * lives on the controller (404-on-off), and the @PreAuthorize permission
 * check happens there too.
 */
@Service
class EmailCampaignService(
    private val campaignRepository: EmailCampaignRepository,
    private val sanitizer: CampaignBodySanitizer,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    @Transactional
    fun create(request: CreateEmailCampaignRequest, actor: User, actorEmail: String): EmailCampaign {
        // Idempotency check FIRST — a double-clicking admin form-submit
        // must not leave two near-identical drafts.
        request.idempotencyKey?.let { key ->
            campaignRepository.findByIdempotencyKey(key)?.let { existing ->
                return existing
            }
        }

        validateAudienceFilterJson(request.audienceFilter)

        val sanitized = sanitizer.sanitize(request.bodyHtml)
        val now = Instant.now(clock)

        val campaign = EmailCampaign(
            title = request.title,
            subject = request.subject,
            bodyHtmlSanitized = sanitized,
            audienceFilter = request.audienceFilter,
            status = EmailCampaignStatus.DRAFT,
            idempotencyKey = request.idempotencyKey,
            createdByUser = actor,
            createdByEmailSnapshot = actorEmail,
            createdByRoleSnapshot = actor.role.name,
            createdAt = now,
            updatedAt = now,
        )
        val saved = campaignRepository.save(campaign)

        auditService.log(
            action = "EMAIL_CAMPAIGN_CREATED",
            actorId = actor.id,
            entityType = "EMAIL_CAMPAIGN",
            entityId = saved.id.toString(),
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "title" to saved.title,
                    "audienceFilterLength" to saved.audienceFilter.length,
                ),
            ),
        )
        return saved
    }

    @Transactional(readOnly = true)
    fun list(status: EmailCampaignStatus?, pageable: Pageable): Page<EmailCampaign> {
        return if (status != null) {
            campaignRepository.findByStatus(status, pageable)
        } else {
            campaignRepository.findAll(pageable)
        }
    }

    @Transactional(readOnly = true)
    fun get(id: UUID): EmailCampaign {
        return campaignRepository.findById(id).orElseThrow {
            NotFoundException("Email campaign not found: $id", ErrorCode.EMAIL_CAMPAIGN_NOT_FOUND)
        }
    }

    @Transactional
    fun update(id: UUID, request: UpdateEmailCampaignRequest, actor: User): EmailCampaign {
        val campaign = getForUpdate(id)
        if (!campaign.status.isMutableDraft) {
            throw BusinessRuleException(
                "Cannot mutate campaign in status ${campaign.status} — only DRAFT is editable",
                ErrorCode.EMAIL_CAMPAIGN_NOT_MUTABLE,
            )
        }
        request.audienceFilter?.let { validateAudienceFilterJson(it) }

        request.title?.let { campaign.title = it }
        request.subject?.let { campaign.subject = it }
        request.bodyHtml?.let { campaign.bodyHtmlSanitized = sanitizer.sanitize(it) }
        request.audienceFilter?.let { campaign.audienceFilter = it }
        campaign.updatedAt = Instant.now(clock)

        val saved = campaignRepository.save(campaign)
        auditService.log(
            action = "EMAIL_CAMPAIGN_DRAFT_UPDATED",
            actorId = actor.id,
            entityType = "EMAIL_CAMPAIGN",
            entityId = saved.id.toString(),
        )
        return saved
    }

    @Transactional
    fun delete(id: UUID, actor: User) {
        val campaign = getForUpdate(id)
        if (!campaign.status.isMutableDraft) {
            throw BusinessRuleException(
                "Cannot delete campaign in status ${campaign.status} — only DRAFT can be deleted",
                ErrorCode.EMAIL_CAMPAIGN_NOT_MUTABLE,
            )
        }
        campaignRepository.delete(campaign)
        auditService.log(
            action = "EMAIL_CAMPAIGN_DELETED",
            actorId = actor.id,
            entityType = "EMAIL_CAMPAIGN",
            entityId = id.toString(),
        )
    }

    /**
     * Pessimistic-write fetch used by [update] / [delete] to keep the
     * DRAFT-mutability gate atomic against a concurrent B3 `/schedule`
     * that flips DRAFT→SCHEDULED. Mirrors the booking-service locking
     * pattern (`BookingRepository.findByIdForUpdate`).
     */
    private fun getForUpdate(id: UUID): EmailCampaign =
        campaignRepository.findByIdForUpdate(id) ?: throw NotFoundException(
            "Email campaign not found: $id",
            ErrorCode.EMAIL_CAMPAIGN_NOT_FOUND,
        )

    /**
     * Parses the JSONB-stored audience filter into a typed [AudienceSpec].
     * Strict — unknown fields raise. Called at preview / schedule time,
     * NOT at draft-save time. Reason: drafts may be incomplete; only
     * preview/schedule require semantic validity.
     *
     * Throws [BusinessRuleException] with
     * [ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER] on any parse
     * failure (malformed JSON, unknown field, type mismatch).
     */
    fun parseAudienceSpec(raw: String): AudienceSpec {
        return try {
            objectMapper.readValue(raw, AudienceSpec::class.java)
        } catch (e: Exception) {
            throw BusinessRuleException(
                "audienceFilter cannot be parsed as AudienceSpec: ${e.message}",
                ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER,
            )
        }
    }

    private fun validateAudienceFilterJson(raw: String) {
        try {
            val node = objectMapper.readTree(raw)
            if (!node.isObject) {
                throw BusinessRuleException(
                    "audienceFilter must be a JSON object",
                    ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER,
                )
            }
        } catch (e: BusinessRuleException) {
            throw e
        } catch (e: Exception) {
            throw BusinessRuleException(
                "audienceFilter is not well-formed JSON: ${e.message}",
                ErrorCode.EMAIL_CAMPAIGN_INVALID_AUDIENCE_FILTER,
            )
        }
    }
}
