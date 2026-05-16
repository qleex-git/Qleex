package com.qleex.notifications.campaigns

import com.google.common.util.concurrent.RateLimiter
import com.qleex.audit.AuditService
import com.qleex.common.config.AppUrlProperties
import com.qleex.notifications.EmailSuppressionService
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.email.MarketingConsentGate
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.notifications.transport.ConfigurationSet
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.postbox.PostboxProperties
import com.qleex.notifications.unsubscribe.UnsubscribeTokenService
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import jakarta.persistence.EntityManager
import jakarta.persistence.PersistenceContext
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executor

/**
 * PR-§11.5 B3b — worker that drives an in-flight campaign through its
 * pending [EmailCampaignSend] rows.
 *
 * Invoked once per scheduler tick per campaign by [EmailCampaignSchedulerJob].
 * Within a single invocation, the processor pulls batches of PENDING send
 * rows (default 100/batch via `FOR UPDATE SKIP LOCKED`), parallelises the
 * per-recipient work onto [campaignExecutor], and paces the outbound rate
 * with a per-process Guava [RateLimiter].
 *
 * Per recipient:
 *  1. Re-check [MarketingConsentGate.mayReceiveCampaign] — consent may
 *     have been revoked between /schedule and now.
 *  2. Resolve the verified EMAIL identity. No identity → SUPPRESSED
 *     (we cannot send).
 *  3. Re-check [EmailSuppressionService.isSuppressed] on the email —
 *     hard bounce / complaint may have landed since /schedule.
 *  4. Render via [EmailCampaignRenderer].
 *  5. Build [OutgoingEmail] tagged with campaignId + campaignSendId
 *     (used by the B3c webhook hook to route bounce/complaint events
 *     back to the campaign).
 *  6. Persist [NotificationDelivery] row with status=PENDING.
 *  7. Call [EmailDeliveryService.send] — synchronous.
 *  8. Update both the delivery row and the send row based on result.
 *  9. Bump campaign.delivered_count atomically.
 *
 * Between batches the processor re-reads the campaign status. CANCELLED
 * or PAUSED halts further pickup (in-flight provider calls finish first).
 *
 * When zero PENDING rows remain → flip campaign status to COMPLETED,
 * set completed_at, audit `EMAIL_CAMPAIGN_COMPLETED`.
 *
 * **Configuration set**: campaigns use `TRANSACTIONAL_UNTRACKED` always.
 * Per-campaign Open/Click tracking would require a dedicated Postbox
 * BROADCAST_TRACKED set provisioned through Terraform (deferred).
 */
@Component
class EmailCampaignBatchProcessor(
    private val campaignRepository: EmailCampaignRepository,
    private val sendRepository: EmailCampaignSendRepository,
    private val deliveryRepository: NotificationDeliveryRepository,
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val consentGate: MarketingConsentGate,
    private val suppressionService: EmailSuppressionService,
    private val renderer: EmailCampaignRenderer,
    private val emailDeliveryService: EmailDeliveryService,
    private val unsubscribeTokenService: UnsubscribeTokenService,
    private val postboxProperties: PostboxProperties,
    private val appUrlProperties: AppUrlProperties,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
    private val campaignsProperties: EmailCampaignsProperties,
    @Qualifier("campaignExecutor") private val executor: Executor,
    @PersistenceContext private val em: EntityManager,
) {
    private val log = LoggerFactory.getLogger(EmailCampaignBatchProcessor::class.java)

    /**
     * Self-injected proxy reference. Spring AOP advice (including
     * `@Transactional`) only fires on calls routed through the bean
     * proxy. `this.method()` from inside the class bypasses the proxy
     * and the `@Transactional` annotation is a no-op (B3c review HIGH).
     * `@Lazy` breaks the constructor-injection cycle.
     */
    @Autowired
    @Lazy
    private lateinit var self: EmailCampaignBatchProcessor

    /**
     * Process all pending sends for [campaignId] in one scheduler invocation.
     * Pulls batches until either drained or campaign transitions to a halt
     * state (CANCELLED / PAUSED). Caller is the scheduler — must be invoked
     * with the campaign already in status=RUNNING.
     */
    fun process(campaignId: UUID) {
        val rateLimiter = RateLimiter.create(campaignsProperties.sendRatePerSecond.toDouble())
        var batchCount = 0
        while (true) {
            val campaign = campaignRepository.findById(campaignId).orElse(null) ?: return
            if (campaign.status != EmailCampaignStatus.RUNNING) {
                log.info(
                    "campaign={} halting batch loop — status changed to {}",
                    campaignId, campaign.status,
                )
                return
            }
            val pending = self.pickPendingBatch(campaignId, limit = BATCH_SIZE)
            if (pending.isEmpty()) {
                completeCampaign(campaign)
                return
            }
            // Dispatch via CompletableFuture and JOIN on the batch before
            // picking the next one. Two correctness guarantees this provides
            // (kotlin-reviewer MED-2 part A+B):
            //   (a) completeCampaign() can't fire while in-flight tasks are
            //       still racing to commit SENT — the next pickPendingBatch
            //       only runs after the current batch finished, so its
            //       "empty" result reflects fully-drained state.
            //   (b) the same sendId can't be dispatched twice across
            //       successive batches in the same tick. Without the join,
            //       at elevated send rates the next pickPendingBatch could
            //       fire before the current batch's processSend TX commits
            //       (status still = PENDING) and re-pick the same row.
            val futures = pending.map { sendId ->
                rateLimiter.acquire()
                java.util.concurrent.CompletableFuture.runAsync(
                    { processSendSafely(campaign, sendId) },
                    executor,
                )
            }
            java.util.concurrent.CompletableFuture.allOf(*futures.toTypedArray()).join()
            batchCount++
            if (batchCount >= MAX_BATCHES_PER_INVOCATION) {
                log.info(
                    "campaign={} yielding after {} batches; next scheduler tick will resume",
                    campaignId, batchCount,
                )
                return
            }
        }
    }

    /**
     * Pull up to [limit] PENDING send rows for [campaignId]. Returns the
     * row IDs only; per-recipient work happens in [processSend] under
     * its own transaction.
     *
     * The `FOR UPDATE SKIP LOCKED` keeps two concurrent pods inside the
     * same SELECT statement from returning overlapping rows, but the lock
     * releases at statement-commit (this @Transactional advice is what
     * holds the lock; called via the [self] proxy reference to avoid
     * self-invocation bypass — see B3c review HIGH). Actual multi-pod
     * idempotency lives in [processSend]'s `if (send.status != PENDING)
     * return` no-op guard.
     */
    @Transactional
    fun pickPendingBatch(campaignId: UUID, limit: Int): List<UUID> {
        val sql = """
            SELECT id FROM email_campaign_sends
            WHERE campaign_id = CAST(? AS uuid) AND status = 'PENDING'
            ORDER BY created_at ASC
            LIMIT $limit
            FOR UPDATE SKIP LOCKED
        """.trimIndent()
        val q = em.createNativeQuery(sql)
        q.setParameter(1, campaignId.toString())
        @Suppress("UNCHECKED_CAST")
        val rows = q.resultList as List<Any?>
        return rows.mapNotNull {
            when (it) {
                is UUID -> it
                is String -> UUID.fromString(it)
                else -> null
            }
        }
    }

    private fun processSendSafely(campaign: EmailCampaign, sendId: UUID) {
        try {
            // Routed via `self` so the @Transactional advice on processSend
            // fires — internal `processSend(...)` would bypass the proxy
            // and run each save() in autocommit, creating a duplicate-send
            // window if the JVM crashes between provider call and status update.
            self.processSend(campaign, sendId)
        } catch (e: Exception) {
            // Catch-all — never let a per-recipient failure poison the
            // executor. The send row's outer TX has already rolled back
            // (any partial writes including attemptCount++ are gone).
            // Without further action, the row stays PENDING and the next
            // scheduler tick re-runs the same exception path forever —
            // the campaign never reaches COMPLETED.
            //
            // Mitigation: record the failed attempt in its OWN REQUIRES_NEW
            // TX so the increment persists despite the outer rollback. Once
            // attemptCount exceeds maxAttempts the row flips to FAILED and
            // the campaign can drain.
            log.error("campaign={} send={} unexpected failure: {}", campaign.id, sendId, e.message, e)
            meterRegistry.counter(METRIC_SENT, "result", "error").increment()
            try {
                self.recordFailedAttempt(sendId, e.message ?: e.javaClass.simpleName)
            } catch (recordErr: Exception) {
                // If THIS fails too, the row will be re-picked; we still got
                // visibility via the log + counter above. No double-throw.
                log.error("campaign={} send={} recordFailedAttempt also failed: {}", campaign.id, sendId, recordErr.message, recordErr)
            }
        }
    }

    /**
     * Persist an attempt increment OUTSIDE the failed `processSend` TX so
     * the counter survives rollback. When attemptCount exceeds
     * [EmailCampaignsProperties.maxAttempts] the row flips to FAILED
     * immediately — required to break the stuck-PENDING loop when an
     * exception keeps recurring per-recipient (renderer misconfiguration,
     * deliveryRepository.save DB blip, etc.). Called only from
     * [processSendSafely]'s catch path.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    fun recordFailedAttempt(sendId: UUID, errorMessage: String) {
        val send = sendRepository.findById(sendId).orElse(null) ?: return
        if (send.status != EmailCampaignSendStatus.PENDING) return
        send.attemptCount += 1
        val truncated = "uncaught: ${errorMessage.take(400)}"
        if (send.attemptCount >= campaignsProperties.maxAttempts) {
            send.status = EmailCampaignSendStatus.FAILED
            send.failedAt = Instant.now(clock)
            send.lastError = truncated
            meterRegistry.counter(METRIC_SENT, "result", "failed_uncaught").increment()
        } else {
            send.lastError = truncated
        }
        sendRepository.save(send)
    }

    /**
     * Send one campaign row end-to-end. Transactional at the row level —
     * the send-row status update commits regardless of executor outcome.
     */
    @Transactional
    fun processSend(campaign: EmailCampaign, sendId: UUID) {
        val send = sendRepository.findById(sendId).orElse(null) ?: return
        if (send.status != EmailCampaignSendStatus.PENDING) return

        val userId = send.user.id ?: return
        if (!consentGate.mayReceiveCampaign(userId)) {
            markSkipped(send, EmailCampaignSendStatus.CONSENT_DENIED, "consent_revoked")
            meterRegistry.counter(METRIC_SENT, "result", "consent_denied").increment()
            return
        }

        val identity = userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(userId, AuthProvider.EMAIL)
        if (identity == null) {
            markSkipped(send, EmailCampaignSendStatus.SUPPRESSED, "no_verified_email")
            meterRegistry.counter(METRIC_SENT, "result", "no_email").increment()
            return
        }
        val email = identity.providerUserId.trim().lowercase()

        if (suppressionService.isSuppressed(email)) {
            markSkipped(send, EmailCampaignSendStatus.SUPPRESSED, "globally_suppressed")
            meterRegistry.counter(METRIC_SENT, "result", "suppressed").increment()
            return
        }

        val user = userRepository.findById(userId).orElse(null) ?: run {
            markSkipped(send, EmailCampaignSendStatus.SUPPRESSED, "user_not_found")
            return
        }

        // Attempt counter must increment BEFORE the provider call so a
        // crash mid-send doesn't leave attempts=0 (would retry forever).
        send.attemptCount += 1
        sendRepository.save(send)

        val result = sendOne(campaign, send, user, email)
        applyResult(campaign, send, result)
    }

    private fun sendOne(
        campaign: EmailCampaign,
        send: EmailCampaignSend,
        user: User,
        recipientEmail: String,
    ): DeliveryResult {
        val deliveryId = UUID.randomUUID()
        // Build via AppUrlProperties so staging / e2e / preview sends embed
        // the right host (a staging email that escapes to a real inbox would
        // otherwise click into the prod suppression API).
        val unsubscribeUrl = appUrlProperties.clientUrl(UNSUBSCRIBE_PATH) +
            "?token=" + unsubscribeTokenService.issue(user.id!!, SuppressionCategory.PROMO_CAMPAIGNS)
        val content = renderer.render(campaign, user.preferredLanguage, deliveryId, unsubscribeUrl)

        val delivery = NotificationDelivery(
            outboxEventId = UUID.randomUUID(), // synthetic — campaigns bypass outbox
            user = user,
            channel = NotificationChannel.EMAIL,
            eventType = CAMPAIGN_EVENT_TYPE,
            recipient = recipientEmail,
            subject = content.subject,
            htmlBody = content.htmlBody,
            plainBody = content.plainBody,
            // B3c — campaign linkage for webhook auto-pause routing
            campaignId = campaign.id,
            campaignSendId = send.id,
            id = deliveryId,
        )
        deliveryRepository.save(delivery)

        val outgoing = OutgoingEmail(
            deliveryId = deliveryId,
            to = recipientEmail,
            from = "${postboxProperties.defaultFromName} <${postboxProperties.defaultFromAddress}>",
            replyTo = postboxProperties.replyToAddress,
            subject = content.subject,
            htmlBody = content.htmlBody,
            plainBody = content.plainBody,
            headers = content.headers,
            tags = mapOf(
                "template" to (content.headers["X-Qleex-Template"] ?: "campaign-body"),
                "locale" to (content.headers["X-Qleex-Locale"] ?: "ru"),
                "deliveryId" to deliveryId.toString(),
                "campaignId" to campaign.id.toString(),
                "campaignSendId" to send.id.toString(),
            ),
            // Marketing campaigns always use TRANSACTIONAL_UNTRACKED — Open/Click
            // tracking would require a dedicated BROADCAST_TRACKED Postbox set
            // and explicit FULL ANALYTICS consent (deferred).
            configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
            attachments = content.attachments,
        )
        return emailDeliveryService.send(outgoing, CAMPAIGN_EVENT_TYPE)
    }

    private fun applyResult(campaign: EmailCampaign, send: EmailCampaignSend, result: DeliveryResult) {
        val now = Instant.now(clock)
        when (result) {
            is DeliveryResult.Sent -> {
                send.status = EmailCampaignSendStatus.SENT
                send.sentAt = now
                sendRepository.save(send)
                campaignRepository.incrementDeliveredCount(campaign.id)
                meterRegistry.counter(METRIC_SENT, "result", "sent").increment()
            }
            is DeliveryResult.Failed -> {
                val isRetryable = result.failureClass == FailureClass.TRANSIENT ||
                    result.failureClass == FailureClass.RATE_LIMITED
                val terminal = !isRetryable || send.attemptCount >= campaignsProperties.maxAttempts
                if (terminal) {
                    send.status = EmailCampaignSendStatus.FAILED
                    send.failedAt = now
                    send.lastError = result.message.take(500)
                    meterRegistry.counter(METRIC_SENT, "result", "failed").increment()
                } else {
                    // Stays PENDING; next batch pickup retries. No backoff
                    // here — Postbox rate-limit is the natural pacer.
                    send.lastError = result.message.take(500)
                    meterRegistry.counter(METRIC_SENT, "result", "retry").increment()
                }
                sendRepository.save(send)
            }
        }
    }

    private fun markSkipped(send: EmailCampaignSend, status: EmailCampaignSendStatus, reason: String) {
        send.status = status
        send.lastError = reason
        send.failedAt = Instant.now(clock)
        sendRepository.save(send)
    }

    private fun completeCampaign(campaign: EmailCampaign) {
        if (campaign.status != EmailCampaignStatus.RUNNING) return
        campaign.status = EmailCampaignStatus.COMPLETED
        campaign.completedAt = Instant.now(clock)
        campaign.updatedAt = Instant.now(clock)
        campaignRepository.save(campaign)
        auditService.log(
            action = "EMAIL_CAMPAIGN_COMPLETED",
            actorId = null,
            entityType = "EMAIL_CAMPAIGN",
            entityId = campaign.id.toString(),
            metadata = objectMapper.writeValueAsString(
                mapOf(
                    "audienceSize" to campaign.audienceSize,
                    "deliveredCount" to campaign.deliveredCount,
                    "bounceCount" to campaign.bounceCount,
                    "complaintCount" to campaign.complaintCount,
                ),
            ),
        )
        log.info(
            "campaign={} COMPLETED — audience={} delivered={} bounces={} complaints={}",
            campaign.id, campaign.audienceSize, campaign.deliveredCount,
            campaign.bounceCount, campaign.complaintCount,
        )
    }

    companion object {
        /** How many send rows to pull per FOR UPDATE SKIP LOCKED batch. */
        const val BATCH_SIZE: Int = 100

        /**
         * Cap on batches per invocation. Without this a 10k campaign would
         * pin one scheduler tick for ~30s; better to yield + let other
         * campaigns get fair share of the executor.
         */
        const val MAX_BATCHES_PER_INVOCATION: Int = 20

        /** Counter for per-recipient send outcomes. Tags: `result`. */
        const val METRIC_SENT: String = "notification.email.campaign.send"

        /** [NotificationDelivery.eventType] for campaign sends. */
        const val CAMPAIGN_EVENT_TYPE: String = "EMAIL_CAMPAIGN_SEND"

        private const val UNSUBSCRIBE_PATH = "/api/v1/public/notifications/unsubscribe"
    }
}
