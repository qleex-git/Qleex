package com.qleex.notifications.campaigns

import com.qleex.auth.AccountContext
import com.qleex.consent.enums.ConsentDecision
import com.qleex.integration.AbstractIntegrationTest
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.repository.NotificationDeliveryRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.TestPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * PR-§11.5 — full lifecycle integration test matrix that the per-batch
 * unit tests cannot cover. Mirrors the acceptance criteria the plan
 * pinned for B3 reliability:
 *  - multi-instance scheduler claim safety (FOR UPDATE SKIP LOCKED)
 *  - crash-resume drains remaining PENDING
 *  - consent revocation between schedule and send → CONSENT_DENIED
 *  - auto-pause on threshold-exceed bounce stream
 *  - per-recipient idempotency on replay
 *  - cancel during RUNNING preserves PENDING rows
 *  - cap refusal at /schedule (422)
 *
 * Each test seeds the minimum users + consents + campaign needed,
 * then exercises the real scheduler/processor/auto-pause beans
 * against a real PostgreSQL via Testcontainers.
 * [EmailDeliveryService] is mocked — we want to test our own state-
 * machine, not actually call Postbox.
 *
 * `audience-cap=10` lets tests with up-to-10 recipients schedule
 * without bumping into the limit; the cap-refusal test seeds 11.
 */
@Tag("integration")
@TestPropertySource(
    properties = [
        "app.email.campaigns.enabled=true",
        "app.email.campaigns.audience-cap=10",
        "app.email.campaigns.send-rate-per-second=100",
        "app.email.campaigns.max-attempts=3",
        "app.email.campaigns.pause-threshold-min-sends=5",
        "app.email.campaigns.bounce-pause-threshold-percent=20.0",
        // UnsubscribeTokenService.issue() needs a non-empty signing key.
        // Test-only HMAC; the real prod value comes from UNSUBSCRIBE_HMAC_SECRET.
        "app.unsubscribe.secret=test-hmac-secret-32-bytes-aaaaaa",
    ],
)
class EmailCampaignLifecycleIntegrationTest : AbstractIntegrationTest() {

    @MockitoBean lateinit var emailDeliveryService: EmailDeliveryService

    @Autowired lateinit var campaignRepository: EmailCampaignRepository
    @Autowired lateinit var sendRepository: EmailCampaignSendRepository
    @Autowired lateinit var deliveryRepository: NotificationDeliveryRepository
    @Autowired lateinit var campaignService: EmailCampaignService
    @Autowired lateinit var batchProcessor: EmailCampaignBatchProcessor
    @Autowired lateinit var schedulerJob: EmailCampaignSchedulerJob
    @Autowired lateinit var autoPauseService: EmailCampaignAutoPauseService
    @Autowired lateinit var campaignsProperties: EmailCampaignsProperties

    private val jdbc: JdbcTemplate by lazy { JdbcTemplate(dataSource) }

    /** Default-stubbed: every send returns Sent. Tests can override per-recipient. */
    private fun stubSendAllOk() {
        whenever(emailDeliveryService.send(any(), any()))
            .thenReturn(DeliveryResult.Sent("postbox-msg-${UUID.randomUUID()}"))
    }

    @AfterEach
    fun cleanupEmailSuppression() {
        // Parent's @AfterEach TRUNCATEs users CASCADE which cleans almost
        // everything via FK. email_suppression has no FK to users and
        // email_campaigns / email_campaign_sends / notification_deliveries
        // are FK'd into users so cascade reaches them. Explicit truncation
        // here as defence-in-depth in case the parent's TRUNCATE list
        // changes.
        jdbc.update(
            "TRUNCATE email_suppression, email_campaign_sends, email_campaigns CASCADE",
        )
    }

    // ── 1. Multi-instance scheduler claim ────────────────────────────────

    @Test
    fun `multi-instance scheduler — two SCHEDULED campaigns claimed across two pickers without overlap`() {
        // Two SCHEDULED past-due campaigns + two concurrent pickers.
        // SKIP LOCKED must ensure each picker claims a DIFFERENT campaign;
        // neither campaign is double-claimed.
        val admin = seedAdmin()
        seedEligibleClient("c1@test.com")
        seedEligibleClient("c2@test.com")
        val draft1 = createDraft(admin, title = "Campaign A")
        val draft2 = createDraft(admin, title = "Campaign B")
        campaignService.schedule(draft1.id, Instant.now().plusSeconds(60), "multi-1", admin)
        campaignService.schedule(draft2.id, Instant.now().plusSeconds(60), "multi-2", admin)
        // Backdate both so scheduler path 1 matches; the service refuses past
        // scheduledAt at /schedule time (correct admin contract), so we go
        // through the front door then nudge the column via SQL.
        jdbc.update("UPDATE email_campaigns SET scheduled_at = now() - interval '5 seconds'")
        // Empty out PENDING sends so path 2 (RUNNING with PENDING) does NOT
        // also re-claim after path 1 commits — isolates the test to path 1.
        jdbc.update("UPDATE email_campaign_sends SET status = 'SENT', sent_at = now()")

        val pool = Executors.newFixedThreadPool(2)
        val barrier = CountDownLatch(1)
        val claims = java.util.concurrent.ConcurrentHashMap.newKeySet<UUID>()
        val errors = mutableListOf<Throwable>()
        try {
            val futures = (0..1).map {
                pool.submit {
                    try {
                        barrier.await()
                        val id = schedulerJob.pickAndPromoteOrResume()
                        if (id != null) claims.add(id)
                    } catch (t: Throwable) {
                        synchronized(errors) { errors.add(t) }
                    }
                }
            }
            barrier.countDown()
            futures.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdown()
        }

        assertTrue(errors.isEmpty(), "no thread should error, got: $errors")
        // Both threads claim — but two DISTINCT campaign IDs. No double-pickup.
        assertEquals(2, claims.size, "two pickers must claim two distinct campaigns (no double-pickup), got: $claims")
        assertTrue(claims.containsAll(listOf(draft1.id, draft2.id)))
        // Both campaigns promoted to RUNNING.
        val statuses = campaignRepository.findAll().associate { it.id to it.status }
        assertEquals(EmailCampaignStatus.RUNNING, statuses[draft1.id])
        assertEquals(EmailCampaignStatus.RUNNING, statuses[draft2.id])
    }

    // ── 2. Crash-resume ──────────────────────────────────────────────────

    @Test
    fun `crash-resume — RUNNING campaign with leftover PENDING sends drains on next scheduler tick`() {
        val admin = seedAdmin()
        val u1 = seedEligibleClient("u1@test.com")
        val u2 = seedEligibleClient("u2@test.com")
        val u3 = seedEligibleClient("u3@test.com")

        val draft = createDraft(admin)
        val scheduled = campaignService.schedule(
            draft.id, Instant.now().plusSeconds(60), reason = "crash-resume", actor = admin,
        )
        // Simulate a prior worker that processed 1 send before "crashing".
        // The campaign is RUNNING but 2 of 3 send rows are still PENDING.
        jdbc.update("UPDATE email_campaigns SET status = 'RUNNING', started_at = now() WHERE id = ?", scheduled.id)
        val sends = sendRepository.findAll().sortedBy { it.createdAt }
        jdbc.update(
            "UPDATE email_campaign_sends SET status = 'SENT', sent_at = now() WHERE id = ?",
            sends.first().id,
        )

        stubSendAllOk()

        // Tick the scheduler. Path 1 (SCHEDULED past-due) finds nothing,
        // path 2 (RUNNING with PENDING) picks the campaign and resumes.
        schedulerJob.tick()

        val final = campaignRepository.findById(scheduled.id).orElseThrow()
        val finalSends = sendRepository.findAll()
        val sentCount = finalSends.count { it.status == EmailCampaignSendStatus.SENT }
        assertEquals(3, sentCount, "all 3 sends must end up SENT (1 pre-existing + 2 newly drained)")
        assertEquals(EmailCampaignStatus.COMPLETED, final.status, "campaign must transition to COMPLETED after drain")
        assertNotNull(final.completedAt)
        // Provider was called exactly twice (for the 2 originally-PENDING rows).
        verify(emailDeliveryService, org.mockito.kotlin.times(2)).send(any(), any())
    }

    // ── 3. Consent revocation race ───────────────────────────────────────

    @Test
    fun `consent revocation between schedule and send → row flips to CONSENT_DENIED, no provider call`() {
        val admin = seedAdmin()
        val granted = (1..3).map { seedEligibleClient("g$it@test.com") }
        val revoked = (1..2).map { seedEligibleClient("r$it@test.com") }
        val draft = createDraft(admin)
        val scheduled = campaignService.schedule(
            draft.id, Instant.now().plusSeconds(60), reason = "consent-race", actor = admin,
        )
        // Promote SCHEDULED → RUNNING manually (avoids relying on scheduler timing).
        jdbc.update("UPDATE email_campaigns SET status = 'RUNNING', started_at = now() WHERE id = ?", scheduled.id)

        // Revoke marketing consent for 2 users between /schedule and worker pickup.
        revoked.forEach { userId ->
            jdbc.update(
                "UPDATE consent_preferences SET marketing = 'DENIED', updated_at = now() WHERE user_id = ?",
                userId,
            )
        }

        stubSendAllOk()
        batchProcessor.process(scheduled.id)

        val sends = sendRepository.findAll()
        val sent = sends.count { it.status == EmailCampaignSendStatus.SENT }
        val denied = sends.count { it.status == EmailCampaignSendStatus.CONSENT_DENIED }
        assertEquals(3, sent, "GRANTED users must SEND")
        assertEquals(2, denied, "DENIED-mid-flight users must flip to CONSENT_DENIED")
        verify(emailDeliveryService, org.mockito.kotlin.times(3)).send(any(), any())
    }

    // ── 4. Auto-pause via bounce stream ─────────────────────────────────

    @Test
    fun `auto-pause — bounce ratio exceeding threshold flips campaign RUNNING → PAUSED + audit`() {
        val admin = seedAdmin()
        val users = (1..6).map { seedEligibleClient("a$it@test.com") }
        val draft = createDraft(admin)
        val scheduled = campaignService.schedule(
            draft.id, Instant.now().plusSeconds(60), reason = "auto-pause", actor = admin,
        )
        // Manually mark deliveredCount=5 (above pause-threshold-min-sends=5) so
        // the threshold check fires; otherwise bounces accumulate but don't pause.
        jdbc.update(
            "UPDATE email_campaigns SET status='RUNNING', started_at=now(), delivered_count=5 WHERE id=?",
            scheduled.id,
        )

        // Build one NotificationDelivery row per recipient with campaign_id set —
        // mirrors what the worker would have created during a real send.
        val sends = sendRepository.findAll()
        val deliveryIds = sends.map { send ->
            createCampaignDelivery(scheduled.id, send.id, send.user.id!!, "a${send.user.id}@test.com")
        }

        // Threshold = 20% of 5 = 1. Two bounces → 40% → exceed. Fire 2 onBounce.
        // First bounce: count=1, ratio=20% (threshold is "current >= threshold")
        // → triggers pause. So one bounce is technically enough; we send two to
        // also verify idempotent already-PAUSED no-op.
        autoPauseService.onBounce(deliveryRepository.findById(deliveryIds[0]).orElseThrow())
        val afterFirst = campaignRepository.findById(scheduled.id).orElseThrow()
        assertEquals(EmailCampaignStatus.PAUSED, afterFirst.status, "first bounce above threshold must PAUSE")
        assertEquals(1L, afterFirst.bounceCount)

        // Second bounce — campaign already PAUSED; evaluateAndMaybePause is a
        // no-op (doesn't re-fire audit). Counter still increments.
        autoPauseService.onBounce(deliveryRepository.findById(deliveryIds[1]).orElseThrow())
        val afterSecond = campaignRepository.findById(scheduled.id).orElseThrow()
        assertEquals(EmailCampaignStatus.PAUSED, afterSecond.status)
        assertEquals(2L, afterSecond.bounceCount, "counter increments even when already PAUSED")
    }

    // ── 5. Per-recipient idempotency replay ─────────────────────────────

    @Test
    fun `idempotency replay — re-running the worker on a drained campaign produces zero extra sends`() {
        val admin = seedAdmin()
        repeat(3) { seedEligibleClient("rep$it@test.com") }
        val draft = createDraft(admin)
        val scheduled = campaignService.schedule(
            draft.id, Instant.now().plusSeconds(60), reason = "replay-test", actor = admin,
        )
        jdbc.update("UPDATE email_campaigns SET status='RUNNING', started_at=now() WHERE id=?", scheduled.id)

        stubSendAllOk()
        batchProcessor.process(scheduled.id)

        val firstPassDeliveries = deliveryRepository.findAll().size
        verify(emailDeliveryService, org.mockito.kotlin.times(3)).send(any(), any())

        // Re-run. All sends are now SENT, pickPendingBatch returns empty,
        // process() calls completeCampaign() — no new provider invocations.
        // The campaign is already COMPLETED so process() also returns immediately
        // on the status guard inside the while-loop.
        batchProcessor.process(scheduled.id)

        // Provider was NOT called again.
        verify(emailDeliveryService, org.mockito.kotlin.times(3)).send(any(), any())
        val secondPassDeliveries = deliveryRepository.findAll().size
        assertEquals(firstPassDeliveries, secondPassDeliveries, "no extra NotificationDelivery rows on replay")
    }

    // ── 6. Cancel during RUNNING ────────────────────────────────────────

    @Test
    fun `cancel during RUNNING — PENDING rows stay PENDING, worker halts on next batch`() {
        val admin = seedAdmin()
        repeat(5) { seedEligibleClient("k$it@test.com") }
        val draft = createDraft(admin)
        val scheduled = campaignService.schedule(
            draft.id, Instant.now().plusSeconds(60), reason = "cancel-test", actor = admin,
        )
        jdbc.update("UPDATE email_campaigns SET status='RUNNING', started_at=now() WHERE id=?", scheduled.id)

        // Cancel BEFORE worker runs. The worker's first iteration reads
        // campaign.status which is now CANCELLED and returns immediately.
        campaignService.cancel(scheduled.id, reason = "operator decision", actor = admin)

        stubSendAllOk()
        batchProcessor.process(scheduled.id)

        val sends = sendRepository.findAll()
        val pending = sends.count { it.status == EmailCampaignSendStatus.PENDING }
        assertEquals(5, pending, "all PENDING rows must stay PENDING after cancel")
        verify(emailDeliveryService, never()).send(any(), any())
        val final = campaignRepository.findById(scheduled.id).orElseThrow()
        assertEquals(EmailCampaignStatus.CANCELLED, final.status, "campaign must remain CANCELLED")
    }

    // ── 8. FK SET NULL snapshot preservation ─────────────────────────────

    @Test
    fun `created_by_email_snapshot survives admin user deletion (FK ON DELETE SET NULL)`() {
        val admin = seedAdmin()
        val adminEmail = "admin-${admin.id}@test.com"
        val draft = createDraft(admin)
        // Sanity — the snapshot column was populated at create time.
        assertEquals(adminEmail, draft.createdByEmailSnapshot)
        assertEquals("ADMIN", draft.createdByRoleSnapshot)

        // Delete the admin (cleanly — first remove the user_auth_identities row
        // since it FK's to users with no SET NULL, then the consent_preferences
        // row which DOES cascade, then the user itself).
        jdbc.update("DELETE FROM user_auth_identities WHERE user_id = ?", admin.id)
        jdbc.update("DELETE FROM users WHERE id = ?", admin.id)

        // The campaign row's created_by_user_id FK has ON DELETE SET NULL —
        // the row survives with createdByUser nulled, but the email + role
        // snapshot columns (denormalised at create time) are preserved
        // verbatim for the audit chain.
        val reloaded = campaignRepository.findById(draft.id).orElseThrow()
        assertEquals(adminEmail, reloaded.createdByEmailSnapshot)
        assertEquals("ADMIN", reloaded.createdByRoleSnapshot)
        assertNull(reloaded.createdByUser, "FK must SET NULL on admin delete; got: ${reloaded.createdByUser}")
    }

    // ── 7. Cap refusal at /schedule ─────────────────────────────────────

    @Test
    fun `schedule refuses 422 when resolved audience exceeds audienceCap`() {
        val admin = seedAdmin()
        // audience-cap is overridden to 10 via @TestPropertySource. Seed 11.
        repeat(11) { seedEligibleClient("cap$it@test.com") }
        val draft = createDraft(admin)

        val ex = assertThrows(com.qleex.common.exception.BusinessRuleException::class.java) {
            campaignService.schedule(
                draft.id, Instant.now().plusSeconds(60), reason = "cap test", actor = admin,
            )
        }
        assertEquals(
            com.qleex.common.response.ErrorCode.EMAIL_CAMPAIGN_AUDIENCE_OVER_CAP,
            ex.errorCode,
        )
        val unchanged = campaignRepository.findById(draft.id).orElseThrow()
        assertEquals(EmailCampaignStatus.DRAFT, unchanged.status, "campaign must stay DRAFT after cap refusal")
        // No send rows were inserted.
        assertEquals(0, sendRepository.findAll().size)
    }

    // ── helpers ─────────────────────────────────────────────────────────

    private fun seedAdmin(): User {
        val admin = userRepository.save(
            User(role = Role.ADMIN, accountContext = AccountContext.CLIENT, name = "Test Admin"),
        )
        // EMAIL identity (needed by CampaignActorEmailResolver during create).
        jdbc.update(
            """
            INSERT INTO user_auth_identities
                (id, user_id, provider, provider_user_id, verified, created_at)
            VALUES (?, ?, 'EMAIL', 'admin-${admin.id}@test.com', TRUE, now())
            """.trimIndent(),
            UUID.randomUUID(), admin.id,
        )
        // ConsentPreferences row for the admin (not strictly required but keeps
        // schema consistent if anyone audits).
        jdbc.update(
            """
            INSERT INTO consent_preferences
                (id, device_id, user_id, functional, analytics, analytics_mode,
                 marketing, consent_version, updated_at, created_at)
            VALUES (?, ?, ?, 'GRANTED', 'GRANTED', 'FULL', 'GRANTED', 1, now(), now())
            """.trimIndent(),
            UUID.randomUUID(), "device-${UUID.randomUUID()}", admin.id,
        )
        return admin
    }

    /** Seed an eligible CLIENT with verified email + GRANTED marketing consent. */
    private fun seedEligibleClient(
        email: String,
        marketing: ConsentDecision = ConsentDecision.GRANTED,
    ): UUID {
        val userId = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO users
                (id, role, status, account_context, preferred_language, gender,
                 failed_login_attempts, created_at)
            VALUES (?, 'CLIENT', 'ACTIVE', 'CLIENT', 'RU', 'NOT_SPECIFIED', 0, now())
            """.trimIndent(),
            userId,
        )
        jdbc.update(
            """
            INSERT INTO user_auth_identities
                (id, user_id, provider, provider_user_id, verified, created_at)
            VALUES (?, ?, 'EMAIL', ?, TRUE, now())
            """.trimIndent(),
            UUID.randomUUID(), userId, email,
        )
        jdbc.update(
            """
            INSERT INTO consent_preferences
                (id, device_id, user_id, functional, analytics, analytics_mode,
                 marketing, consent_version, updated_at, created_at)
            VALUES (?, ?, ?, 'GRANTED', 'UNDECIDED', 'OFF', ?, 1, now(), now())
            """.trimIndent(),
            UUID.randomUUID(), "device-${UUID.randomUUID()}", userId, marketing.name,
        )
        return userId
    }

    /**
     * Creates a DRAFT campaign AND immediately approves it via a
     * disposable second admin so `service.schedule` (which since V56
     * gates on `approved_by_user_id IS NOT NULL`) accepts it. The
     * tests in this file aren't about the two-operator review flow
     * itself — that's covered by `EmailCampaignServiceTest`. Hiding
     * the approval step in the helper keeps test bodies focused on
     * scheduling / worker / auto-pause / cancel behaviour.
     */
    private fun createDraft(admin: User, title: String = "Integration test campaign"): EmailCampaign {
        val draft = campaignService.create(
            request = CreateEmailCampaignRequest(
                title = title,
                subject = "Test subject",
                bodyHtml = "<p>Hello!</p><p>This is the test campaign body.</p>",
                audienceFilter = "{}",
            ),
            actor = admin,
            actorEmail = "admin-${admin.id}@test.com",
        )
        val approver = seedSecondAdmin()
        val approved = campaignService.approve(draft.id, "integration test auto-approval", approver)
        // approve() now sends a campaign-approved notification to the creator via
        // emailDeliveryService.send. Reset the mock so each test counts only its own
        // campaign-batch sends, not this setup-time side-effect.
        clearInvocations(emailDeliveryService)
        return approved
    }

    /**
     * Seeds a per-test secondary admin so the two-operator approval
     * gate passes (approver != creator). Identity row is required by
     * `CampaignActorEmailResolver` if downstream service ever resolves
     * the approver's email; cheap to maintain.
     */
    private fun seedSecondAdmin(): User {
        val approver = userRepository.save(
            User(role = Role.ADMIN, accountContext = AccountContext.CLIENT, name = "Test Approver"),
        )
        jdbc.update(
            """
            INSERT INTO user_auth_identities
                (id, user_id, provider, provider_user_id, verified, created_at)
            VALUES (?, ?, 'EMAIL', 'approver-${approver.id}@test.com', TRUE, now())
            """.trimIndent(),
            UUID.randomUUID(), approver.id,
        )
        return approver
    }

    private fun createCampaignDelivery(
        campaignId: UUID,
        sendId: UUID,
        userId: UUID,
        recipient: String,
    ): UUID {
        val deliveryId = UUID.randomUUID()
        // V55: outbox_event_id is NULL for campaign deliveries; campaign_id
        // is the source link. The CHECK constraint allows this.
        jdbc.update(
            """
            INSERT INTO notification_deliveries
                (id, outbox_event_id, user_id, channel, event_type, recipient,
                 status, attempts, max_attempts, created_at, campaign_id, campaign_send_id)
            VALUES (?, NULL, ?, 'EMAIL', 'EMAIL_CAMPAIGN_SEND', ?, 'SENT', 1, 5, now(), ?, ?)
            """.trimIndent(),
            deliveryId, userId, recipient, campaignId, sendId,
        )
        return deliveryId
    }
}
