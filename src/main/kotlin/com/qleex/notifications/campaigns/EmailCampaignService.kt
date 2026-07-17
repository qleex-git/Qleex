package com.qleex.notifications.campaigns

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.users.entity.User
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.Locale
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
    private val audienceQueryService: AudienceQueryService,
    private val campaignsProperties: EmailCampaignsProperties,
    private val lifecycleEmailService: LifecycleEmailService,
    private val appUrlProperties: com.qleex.common.config.AppUrlProperties,
    @PersistenceContext private val em: EntityManager,
) {
    private val log = LoggerFactory.getLogger(EmailCampaignService::class.java)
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

    // ── lifecycle transitions (B3) ───────────────────────────────────────

    /**
     * DRAFT → SCHEDULED. Inside SERIALIZABLE TX:
     *  1. PESSIMISTIC_WRITE lock the campaign row.
     *  2. Refuse if not DRAFT, or if scheduledAt is in the past.
     *  3. Resolve audience (List<UUID>) via [AudienceQueryService].
     *  4. Refuse 422 if audience > [EmailCampaignsProperties.audienceCap].
     *  5. Bulk INSERT pending [EmailCampaignSend] rows (one per resolved
     *     user) via a single `INSERT … SELECT FROM unnest(?)` statement.
     *  6. Flip status DRAFT→SCHEDULED, set [scheduledAt] + [audienceSize].
     *  7. Audit `EMAIL_CAMPAIGN_SCHEDULED` with audience size + scheduledAt.
     *
     * SERIALIZABLE matters because two admins scheduling the same draft
     * concurrently would otherwise both pass the DRAFT-check, both
     * snapshot the audience, and double-write the sends rows. The unique
     * `(campaign_id, user_id)` constraint protects against the latter but
     * the operator-facing "double-scheduled" UX is bad.
     */
    @Transactional(isolation = Isolation.SERIALIZABLE)
    fun schedule(id: UUID, scheduledAt: Instant, reason: String, actor: User): EmailCampaign {
        val now = Instant.now(clock)
        if (scheduledAt.isBefore(now)) {
            throw BusinessRuleException(
                "scheduledAt must not be in the past (now=$now, scheduledAt=$scheduledAt)",
                ErrorCode.EMAIL_CAMPAIGN_INVALID_SCHEDULE_TIME,
            )
        }

        val campaign = getForUpdate(id)
        if (campaign.status != EmailCampaignStatus.DRAFT) {
            throw BusinessRuleException(
                "Cannot schedule campaign in status ${campaign.status} — only DRAFT can be scheduled",
                ErrorCode.EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION,
            )
        }
        // V56 two-operator gate: a DRAFT must be approved by someone OTHER
        // than its creator before /schedule is allowed. See
        // `docs/runbooks/email-campaigns-content-review.md` for the
        // 10-point checklist Operator B walks through pre-approval.
        if (campaign.approvedByUser == null || campaign.approvedAt == null) {
            throw BusinessRuleException(
                "Campaign ${campaign.id} is not approved. Operator B must call /approve after walking through the content-review checklist.",
                ErrorCode.EMAIL_CAMPAIGN_NOT_APPROVED,
            )
        }

        val spec = parseAudienceSpec(campaign.audienceFilter)
        val audience = audienceQueryService.resolve(spec)
        val cap = campaignsProperties.audienceCap
        if (audience.size > cap) {
            throw BusinessRuleException(
                "Resolved audience (${audience.size}) exceeds cap ($cap). Refine the filter or raise the cap.",
                ErrorCode.EMAIL_CAMPAIGN_AUDIENCE_OVER_CAP,
            )
        }

        insertPendingSends(campaign.id, audience)

        campaign.status = EmailCampaignStatus.SCHEDULED
        campaign.scheduledAt = scheduledAt
        campaign.audienceSize = audience.size.toLong()
        campaign.updatedAt = now

        val saved = campaignRepository.save(campaign)
        auditService.log(
            action = "EMAIL_CAMPAIGN_SCHEDULED",
            actorId = actor.id,
            entityType = "EMAIL_CAMPAIGN",
            entityId = saved.id.toString(),
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "audienceSize" to audience.size,
                    "scheduledAt" to scheduledAt.toString(),
                ),
            ),
            reason = reason,
        )
        return saved
    }

    /**
     * V56 two-operator review — APPROVE.
     *
     * Operator B (the approver) signs off on a DRAFT campaign after
     * walking through the 10-point content-review checklist
     * (`docs/runbooks/email-campaigns-content-review.md`). Sets
     * `approved_by_user_id`, `approved_at`, `review_notes` and emits
     * `EMAIL_CAMPAIGN_REVIEW_APPROVED`. After this call succeeds,
     * `/schedule` is unlocked.
     *
     * Refuses with:
     *  - `EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION` if status != DRAFT
     *    (already-scheduled campaigns don't need re-approval).
     *  - `EMAIL_CAMPAIGN_SELF_APPROVAL_FORBIDDEN` if the approver's user
     *    id matches the creator's — the two-operator rule's whole point.
     */
    @Transactional
    fun approve(id: UUID, reviewNotes: String, actor: User): EmailCampaign {
        val campaign = getForUpdate(id)
        if (campaign.status != EmailCampaignStatus.DRAFT) {
            throw BusinessRuleException(
                "Cannot approve campaign in status ${campaign.status} — only DRAFT can be approved",
                ErrorCode.EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION,
            )
        }
        val creatorId = campaign.createdByUser?.id
        if (creatorId != null && creatorId == actor.id) {
            throw BusinessRuleException(
                "Self-approval forbidden: approver must differ from campaign creator (two-operator rule, plan §11.5 / DPIA § 7).",
                ErrorCode.EMAIL_CAMPAIGN_SELF_APPROVAL_FORBIDDEN,
            )
        }
        campaign.approvedByUser = actor
        campaign.approvedAt = Instant.now(clock)
        campaign.reviewNotes = reviewNotes
        campaign.updatedAt = Instant.now(clock)
        val saved = campaignRepository.save(campaign)
        auditService.log(
            action = "EMAIL_CAMPAIGN_REVIEW_APPROVED",
            actorId = actor.id,
            entityType = "EMAIL_CAMPAIGN",
            entityId = saved.id.toString(),
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "createdBy" to creatorId?.toString(),
                    "approvedBy" to actor.id.toString(),
                ),
            ),
            reason = reviewNotes,
        )

        // Phase C+ part 4: notify the campaign creator (Operator A) that
        // their draft was approved. Best-effort — failure here does NOT
        // roll back the approval; the audit row + db state are authoritative.
        val creatorEmail = campaign.createdByEmailSnapshot
        if (!creatorEmail.isNullOrBlank()) {
            runCatching {
                lifecycleEmailService.sendCampaignReviewApproved(
                    to = creatorEmail,
                    locale = campaign.createdByUser?.preferredLanguage
                        ?.let { Locale.forLanguageTag(it.name.lowercase()) }
                        ?: Locale.forLanguageTag("ru"),
                    campaignTitle = campaign.title,
                    approverName = actor.name?.takeIf { it.isNotBlank() } ?: "Qleex admin",
                    approvedAt = campaign.approvedAt!!,
                    reviewNotes = reviewNotes.takeIf { it.isNotBlank() },
                    ctaUrl = appUrlProperties.adminUrl("/campaigns/${campaign.id}"),
                )
            }.onFailure { ex ->
                log.warn("sendCampaignReviewApproved failed for campaign={}: {}", campaign.id, ex.message)
            }
        }
        return saved
    }

    /**
     * V56 two-operator review — REJECT.
     *
     * Operator B asks for fixes. Clears any prior approval (returns the
     * campaign to needs-review) and stores the rejection notes on the
     * campaign. Operator A is expected to address the notes and request
     * a fresh review.
     *
     * Allowed only on DRAFT — already-scheduled campaigns are managed
     * via /pause + /cancel.
     */
    @Transactional
    fun reject(id: UUID, reviewNotes: String, actor: User): EmailCampaign {
        val campaign = getForUpdate(id)
        if (campaign.status != EmailCampaignStatus.DRAFT) {
            throw BusinessRuleException(
                "Cannot reject campaign in status ${campaign.status} — only DRAFT review can be rejected",
                ErrorCode.EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION,
            )
        }
        val priorApprovedBy = campaign.approvedByUser?.id?.toString()
        campaign.approvedByUser = null
        campaign.approvedAt = null
        campaign.reviewNotes = reviewNotes
        campaign.updatedAt = Instant.now(clock)
        val saved = campaignRepository.save(campaign)
        auditService.log(
            action = "EMAIL_CAMPAIGN_REVIEW_REJECTED",
            actorId = actor.id,
            entityType = "EMAIL_CAMPAIGN",
            entityId = saved.id.toString(),
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "rejectedBy" to actor.id.toString(),
                    "clearedPriorApprovedBy" to priorApprovedBy,
                ),
            ),
            reason = reviewNotes,
        )

        // Phase C+ part 4: notify the creator that their draft was returned.
        val creatorEmail = campaign.createdByEmailSnapshot
        if (!creatorEmail.isNullOrBlank()) {
            runCatching {
                lifecycleEmailService.sendCampaignReviewRejected(
                    to = creatorEmail,
                    locale = campaign.createdByUser?.preferredLanguage
                        ?.let { Locale.forLanguageTag(it.name.lowercase()) }
                        ?: Locale.forLanguageTag("ru"),
                    campaignTitle = campaign.title,
                    reviewerName = actor.name?.takeIf { it.isNotBlank() } ?: "Qleex admin",
                    reviewedAt = campaign.updatedAt,
                    reviewNotes = reviewNotes.takeIf { it.isNotBlank() },
                    ctaUrl = appUrlProperties.adminUrl("/campaigns/${campaign.id}"),
                )
            }.onFailure { ex ->
                log.warn("sendCampaignReviewRejected failed for campaign={}: {}", campaign.id, ex.message)
            }
        }
        return saved
    }

    /**
     * Cancel a campaign. Allowed from DRAFT, SCHEDULED, RUNNING, PAUSED.
     * PENDING send rows are NOT deleted — the worker (B3b) treats a
     * cancelled campaign as a hard-stop and skips remaining pickup.
     *
     * Audit fires unconditionally. The campaign moves to terminal status
     * CANCELLED and cannot be resumed (re-schedule = create a new draft).
     */
    @Transactional
    fun cancel(id: UUID, reason: String, actor: User): EmailCampaign =
        transitionTo(
            id,
            target = EmailCampaignStatus.CANCELLED,
            allowedFrom = setOf(
                EmailCampaignStatus.DRAFT,
                EmailCampaignStatus.SCHEDULED,
                EmailCampaignStatus.RUNNING,
                EmailCampaignStatus.PAUSED,
            ),
            auditAction = "EMAIL_CAMPAIGN_CANCELLED",
            reason = reason,
            actor = actor,
        )

    /**
     * Pause an in-flight or scheduled campaign. Worker (B3b) checks
     * status before each batch pickup; PAUSED halts further sends but
     * does not abandon already-in-flight provider calls (those complete
     * normally — at-most-once per recipient is the goal, not at-zero).
     */
    @Transactional
    fun pause(id: UUID, reason: String, actor: User): EmailCampaign =
        transitionTo(
            id,
            target = EmailCampaignStatus.PAUSED,
            allowedFrom = setOf(EmailCampaignStatus.SCHEDULED, EmailCampaignStatus.RUNNING),
            auditAction = "EMAIL_CAMPAIGN_PAUSED",
            reason = reason,
            actor = actor,
        )

    /**
     * Resume a paused campaign. Goes back to SCHEDULED so the worker
     * picks it up on next tick. Does NOT re-snapshot the audience —
     * the original send rows from /schedule remain authoritative.
     */
    @Transactional
    fun resume(id: UUID, reason: String, actor: User): EmailCampaign =
        transitionTo(
            id,
            target = EmailCampaignStatus.SCHEDULED,
            allowedFrom = setOf(EmailCampaignStatus.PAUSED),
            auditAction = "EMAIL_CAMPAIGN_RESUMED",
            reason = reason,
            actor = actor,
        )

    private fun transitionTo(
        id: UUID,
        target: EmailCampaignStatus,
        allowedFrom: Set<EmailCampaignStatus>,
        auditAction: String,
        reason: String,
        actor: User,
    ): EmailCampaign {
        val campaign = getForUpdate(id)
        if (campaign.status !in allowedFrom) {
            throw BusinessRuleException(
                "Cannot transition campaign from ${campaign.status} to $target. Allowed-from: $allowedFrom.",
                ErrorCode.EMAIL_CAMPAIGN_INVALID_STATE_TRANSITION,
            )
        }
        val from = campaign.status
        campaign.status = target
        campaign.updatedAt = Instant.now(clock)
        val saved = campaignRepository.save(campaign)
        auditService.log(
            action = auditAction,
            actorId = actor.id,
            entityType = "EMAIL_CAMPAIGN",
            entityId = saved.id.toString(),
            metadata = objectMapper.writeValueAsString(
                mapOf("from" to from.name, "to" to target.name),
            ),
            reason = reason,
        )
        return saved
    }

    /**
     * Bulk-insert `email_campaign_sends` rows for the audience snapshot.
     * Uses a single `INSERT … SELECT FROM unnest()` so a 10k-recipient
     * campaign is one DB roundtrip instead of 10k JPA saves.
     *
     * The UNIQUE(campaign_id, user_id) constraint prevents duplicate
     * inserts on a re-schedule retry; we use `ON CONFLICT DO NOTHING`
     * to keep the operation idempotent at the row level.
     */
    private fun insertPendingSends(campaignId: UUID, userIds: List<UUID>) {
        if (userIds.isEmpty()) return
        val sql = """
            INSERT INTO email_campaign_sends
                (id, campaign_id, user_id, status, attempt_count, created_at, updated_at)
            SELECT gen_random_uuid(), CAST(? AS uuid), user_id, 'PENDING', 0, now(), now()
            FROM unnest(CAST(? AS uuid[])) AS t(user_id)
            ON CONFLICT (campaign_id, user_id) DO NOTHING
        """.trimIndent()
        val q = em.createNativeQuery(sql)
        q.setParameter(1, campaignId.toString())
        q.setParameter(2, userIds.joinToString(prefix = "{", postfix = "}") { it.toString() })
        q.executeUpdate()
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
