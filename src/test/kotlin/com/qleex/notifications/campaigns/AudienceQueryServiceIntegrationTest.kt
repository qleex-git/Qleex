package com.qleex.notifications.campaigns

import com.qleex.consent.enums.ConsentDecision
import com.qleex.integration.AbstractIntegrationTest
import com.qleex.users.enums.Role
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.util.UUID

/**
 * PR-§11.5 B2 — full audience-query gate matrix against a real
 * PostgreSQL via Testcontainers. Each test seeds the minimum users +
 * consents + bookings + suppressions + opt-outs needed to assert ONE
 * eligibility gate, then calls [AudienceQueryService.count] /
 * [AudienceQueryService.sampleMaskedEmails] and verifies the expected
 * inclusion/exclusion.
 *
 * Fixture style: raw JDBC inserts via [JdbcTemplate] for two reasons:
 *  - seeding through JPA would require a master_profile + master_service
 *    chain for every booking (not the concern of this test)
 *  - the SQL the service runs is itself native — testing against a
 *    fixture inserted via native is one less layer of translation
 */
@Tag("integration")
class AudienceQueryServiceIntegrationTest : AbstractIntegrationTest() {

    @Autowired private lateinit var audienceQueryService: AudienceQueryService

    private val jdbc: JdbcTemplate by lazy { JdbcTemplate(dataSource) }

    @AfterEach
    fun cleanupBetweenTests() {
        // Child @AfterEach runs BEFORE the parent's (JUnit 5 guarantee:
        // superclass @AfterEach methods run after subclass @AfterEach methods).
        // Parent's cleanDatabase does `TRUNCATE ... users CASCADE` — PostgreSQL
        // TRUNCATE CASCADE follows FK refs regardless of ON DELETE clause, so
        // notification_category_opt_outs + consent_preferences DO get cleaned
        // by the parent. We add explicit truncation here as defence-in-depth
        // (so this test stays deterministic even if the parent's TRUNCATE list
        // is ever pared down). email_suppression has NO FK to users — must be
        // cleaned here regardless, otherwise suppressed-state leaks per-email.
        jdbc.update("TRUNCATE email_suppression, notification_category_opt_outs")
    }

    // ── unconditional eligibility gates ──────────────────────────────────

    @Test
    fun `eligible user is counted`() {
        seedEligibleClient("e1@test.com")
        assertEquals(1L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `staff roles are excluded by default (not in CLIENT+MASTER)`() {
        seedEligibleClient("admin@test.com", role = Role.ADMIN)
        seedEligibleClient("support@test.com", role = Role.SUPPORT)
        seedEligibleClient("finance@test.com", role = Role.FINANCE)
        seedEligibleClient("super-admin@test.com", role = Role.SUPER_ADMIN)
        seedEligibleClient("client@test.com", role = Role.CLIENT)

        assertEquals(1L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `user without verified EMAIL identity is excluded`() {
        seedEligibleClient("nope@test.com", withVerifiedEmail = false)
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `marketing UNDECIDED is excluded`() {
        seedEligibleClient("undecided@test.com", marketing = ConsentDecision.UNDECIDED)
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `marketing DENIED is excluded`() {
        seedEligibleClient("denied@test.com", marketing = ConsentDecision.DENIED)
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `email suppression (HARD_BOUNCE) excludes user`() {
        seedEligibleClient("bounced@test.com")
        suppressEmail("bounced@test.com", reason = "HARD_BOUNCE")
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `email suppression is case-insensitive on lookup`() {
        seedEligibleClient("MixedCase@test.com")
        // Suppression-list stores lowercased; the query LOWER-folds the identity side.
        suppressEmail("mixedcase@test.com", reason = "COMPLAINT")
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `PROMO_CAMPAIGNS opt-out excludes user`() {
        val uid = seedEligibleClient("optout@test.com")
        addOptOut(uid, "PROMO_CAMPAIGNS")
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `DAILY_SUMMARY opt-out does NOT affect campaign audience (different bucket)`() {
        val uid = seedEligibleClient("daily-opt-out@test.com")
        addOptOut(uid, "DAILY_SUMMARY")
        assertEquals(1L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `deletion_finalized_at user is excluded`() {
        val uid = seedEligibleClient("deleted@test.com")
        jdbc.update("UPDATE users SET deletion_finalized_at = now() WHERE id = ?", uid)
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `non-ACTIVE status excludes user (SUSPENDED)`() {
        val uid = seedEligibleClient("suspended@test.com")
        jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", uid)
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `BANNED status excludes user`() {
        val uid = seedEligibleClient("banned@test.com")
        jdbc.update("UPDATE users SET status = 'BANNED' WHERE id = ?", uid)
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `PENDING_DELETION status excludes user (152-ФЗ — user requested deletion)`() {
        // Critical eligibility gate: a user who requested deletion has NOT yet
        // had deletion_finalized_at set (finalizer is async). Only the ACTIVE
        // status check excludes them; deletion_finalized_at IS NULL is true.
        val uid = seedEligibleClient("pending-deletion@test.com")
        jdbc.update("UPDATE users SET status = 'PENDING_DELETION' WHERE id = ?", uid)
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    @Test
    fun `DELETED status excludes user`() {
        val uid = seedEligibleClient("deleted-status@test.com")
        jdbc.update("UPDATE users SET status = 'DELETED' WHERE id = ?", uid)
        assertEquals(0L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    // ── spec filters ─────────────────────────────────────────────────────

    @Test
    fun `roles filter narrows to explicit list`() {
        seedEligibleClient("c1@test.com", role = Role.CLIENT)
        seedEligibleClient("m1@test.com", role = Role.MASTER)
        assertEquals(1L, audienceQueryService.count(AudienceSpec(roles = listOf(Role.CLIENT))))
        assertEquals(1L, audienceQueryService.count(AudienceSpec(roles = listOf(Role.MASTER))))
        assertEquals(2L, audienceQueryService.count(AudienceSpec(roles = listOf(Role.CLIENT, Role.MASTER))))
    }

    @Test
    fun `registeredAfter filters on users created_at`() {
        seedEligibleClient("old@test.com", createdAt = Instant.parse("2024-01-01T00:00:00Z"))
        seedEligibleClient("new@test.com", createdAt = Instant.parse("2026-01-01T00:00:00Z"))

        val cut = Instant.parse("2025-06-01T00:00:00Z")
        assertEquals(1L, audienceQueryService.count(AudienceSpec(registeredAfter = cut)))
    }

    @Test
    fun `hasBookings true counts only users with at least one non-CANCELLED booking`() {
        val booked = seedEligibleClient("booked@test.com")
        seedEligibleClient("canceller@test.com").also { canceller ->
            val (m, s) = seedMasterAndService()
            seedBooking(canceller, m, s, status = "CANCELLED", startsAt = Instant.parse("2026-01-01T11:00:00Z"))
            seedBooking(booked, m, s, status = "COMPLETED", startsAt = Instant.parse("2026-01-01T10:00:00Z"))
        }
        seedEligibleClient("never@test.com")

        // 4 eligible total: booked, canceller, never, plus the MASTER user created by
        // seedMasterAndService(). Master has 0 bookings (counts as hasBookings=false).
        assertEquals(1L, audienceQueryService.count(AudienceSpec(hasBookings = true)))
        assertEquals(3L, audienceQueryService.count(AudienceSpec(hasBookings = false)))
        assertEquals(4L, audienceQueryService.count(AudienceSpec(hasBookings = null)))
    }

    @Test
    fun `totalBookingsMin counts only non-CANCELLED`() {
        val many = seedEligibleClient("many@test.com")
        val (masterId, serviceId) = seedMasterAndService()
        // 3 completed + 2 cancelled = 3 effective
        repeat(3) { seedBooking(many, masterId, serviceId, status = "COMPLETED", startsAt = Instant.parse("2026-01-0${it + 1}T10:00:00Z")) }
        repeat(2) { seedBooking(many, masterId, serviceId, status = "CANCELLED", startsAt = Instant.parse("2026-02-0${it + 1}T10:00:00Z")) }

        assertEquals(1L, audienceQueryService.count(AudienceSpec(totalBookingsMin = 3)))
        assertEquals(0L, audienceQueryService.count(AudienceSpec(totalBookingsMin = 4)))
    }

    @Test
    fun `lastBookingAfter filters on starts_at`() {
        val recent = seedEligibleClient("recent@test.com")
        val ancient = seedEligibleClient("ancient@test.com")
        val (masterId, serviceId) = seedMasterAndService()
        seedBooking(recent, masterId, serviceId, status = "COMPLETED", startsAt = Instant.parse("2026-04-01T10:00:00Z"))
        seedBooking(ancient, masterId, serviceId, status = "COMPLETED", startsAt = Instant.parse("2024-01-01T10:00:00Z"))

        val cut = Instant.parse("2025-06-01T00:00:00Z")
        assertEquals(1L, audienceQueryService.count(AudienceSpec(lastBookingAfter = cut)))
    }

    // ── sample masked emails ─────────────────────────────────────────────

    @Test
    fun `sampleMaskedEmails returns up to limit masked emails (hash-randomised order)`() {
        seedEligibleClient("alice@test.com", createdAt = Instant.parse("2026-01-01T00:00:00Z"))
        seedEligibleClient("bob@test.com", createdAt = Instant.parse("2026-02-01T00:00:00Z"))
        seedEligibleClient("carol@test.com", createdAt = Instant.parse("2026-03-01T00:00:00Z"))

        val sample = audienceQueryService.sampleMaskedEmails(AudienceSpec.EMPTY, limit = 2)
        assertEquals(2, sample.size)
        // Order is `ORDER BY md5(u.id::text)` (security-review fix: defeats
        // sequential-enumeration attack). All three candidates have the
        // shape `?***@test.com` — assert exactly two come back, each from
        // the expected first-char set.
        val firstChars = sample.map { it.first() }.toSet()
        val candidates = setOf('a', 'b', 'c')
        assertTrue(
            firstChars.isNotEmpty() && firstChars.all { it in candidates },
            "expected first-chars from $candidates, got $firstChars (full: $sample)",
        )
        // Every masked sample retains the @test.com domain (mask format invariant).
        assertTrue(sample.all { it.endsWith("@test.com") }, "all entries must mask as ?***@test.com, got: $sample")
    }

    @Test
    fun `sampleMaskedEmails returns empty list when no eligible users`() {
        // No users at all
        assertTrue(audienceQueryService.sampleMaskedEmails(AudienceSpec.EMPTY).isEmpty())
    }

    // ── userIds filter (canary use case) ─────────────────────────────────

    @Test
    fun `userIds filter narrows to explicit ID allow-list (intersects with other filters)`() {
        val u1 = seedEligibleClient("k1@test.com")
        val u2 = seedEligibleClient("k2@test.com")
        val u3 = seedEligibleClient("k3@test.com")
        seedEligibleClient("k4@test.com") // not in the allow-list — must be excluded

        // Allow-list of 3. Audience query intersects with all eligibility gates
        // — but here all 4 users are eligible, so filter alone narrows to 3.
        val spec = AudienceSpec(userIds = listOf(u1, u2, u3))
        assertEquals(3L, audienceQueryService.count(spec))

        // Sample also respects the filter.
        val sample = audienceQueryService.sampleMaskedEmails(spec, limit = 10)
        assertEquals(3, sample.size)
    }

    @Test
    fun `userIds + role filter is intersection, not union`() {
        val client = seedEligibleClient("c@test.com", role = Role.CLIENT)
        val master = seedEligibleClient("m@test.com", role = Role.MASTER)
        // userIds includes both; roles=[CLIENT] narrows to just the client.
        val spec = AudienceSpec(
            roles = listOf(Role.CLIENT),
            userIds = listOf(client, master),
        )
        assertEquals(1L, audienceQueryService.count(spec))
    }

    @Test
    fun `userIds filter — ineligible user (DENIED consent) still excluded by hard gate`() {
        val granted = seedEligibleClient("g@test.com")
        val denied = seedEligibleClient("d@test.com", marketing = com.qleex.consent.enums.ConsentDecision.DENIED)
        val spec = AudienceSpec(userIds = listOf(granted, denied))
        // Hard eligibility gates (consent != GRANTED) override the allow-list.
        assertEquals(1L, audienceQueryService.count(spec))
    }

    // ── kitchen-sink — plan §11.5 cardinality fixture ────────────────────

    @Test
    fun `cardinality fixture — 30 mixed users, only the eligible 10 are counted`() {
        // 10 eligible
        repeat(10) { seedEligibleClient("ok-$it@test.com", role = Role.CLIENT) }
        // 5 staff
        repeat(5) { seedEligibleClient("admin-$it@test.com", role = Role.ADMIN) }
        // 5 marketing DENIED
        repeat(5) { seedEligibleClient("denied-$it@test.com", marketing = ConsentDecision.DENIED) }
        // 5 suppressed
        repeat(5) {
            val email = "supp-$it@test.com"
            seedEligibleClient(email)
            suppressEmail(email, reason = "MANUAL")
        }
        // 5 opted-out PROMO_CAMPAIGNS
        repeat(5) {
            val uid = seedEligibleClient("opt-$it@test.com")
            addOptOut(uid, "PROMO_CAMPAIGNS")
        }

        assertEquals(10L, audienceQueryService.count(AudienceSpec.EMPTY))
    }

    // ── seeders ──────────────────────────────────────────────────────────

    private fun seedEligibleClient(
        email: String,
        role: Role = Role.CLIENT,
        marketing: ConsentDecision = ConsentDecision.GRANTED,
        withVerifiedEmail: Boolean = true,
        createdAt: Instant = Instant.parse("2026-01-01T00:00:00Z"),
    ): UUID {
        val userId = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO users
                (id, role, status, account_context, preferred_language, gender,
                 failed_login_attempts, created_at)
            VALUES (?, ?, 'ACTIVE', 'CLIENT', 'RU', 'NOT_SPECIFIED', 0, ?)
            """.trimIndent(),
            userId, role.name, java.sql.Timestamp.from(createdAt),
        )
        if (withVerifiedEmail) {
            jdbc.update(
                """
                INSERT INTO user_auth_identities
                    (id, user_id, provider, provider_user_id, verified, created_at)
                VALUES (?, ?, 'EMAIL', ?, TRUE, now())
                """.trimIndent(),
                UUID.randomUUID(), userId, email,
            )
        }
        // consent_preferences always written — eligibility cares about marketing column.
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

    private fun suppressEmail(email: String, reason: String) {
        jdbc.update(
            "INSERT INTO email_suppression (email, reason, created_at) VALUES (?, ?, now())",
            email.lowercase(), reason,
        )
    }

    private fun addOptOut(userId: UUID, category: String) {
        jdbc.update(
            "INSERT INTO notification_category_opt_outs (id, user_id, category, created_at) VALUES (?, ?, ?, now())",
            UUID.randomUUID(), userId, category,
        )
    }

    private fun seedMasterAndService(): Pair<UUID, UUID> {
        val masterUserId = seedEligibleClient("master-${UUID.randomUUID()}@test.com", role = Role.MASTER)
        val profileId = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO master_profiles
                (id, user_id, display_name, city, timezone, created_at, updated_at)
            VALUES (?, ?, 'Master', 'Moscow', 'Europe/Moscow', now(), now())
            """.trimIndent(),
            profileId, masterUserId,
        )
        val serviceId = UUID.randomUUID()
        jdbc.update(
            """
            INSERT INTO master_services
                (id, master_id, name, price_kopecks, duration_minutes, is_active, created_at, sort_order, auto_confirm)
            VALUES (?, ?, 'svc', 100000, 60, TRUE, now(), 0, FALSE)
            """.trimIndent(),
            serviceId, profileId,
        )
        return profileId to serviceId
    }

    private fun seedBooking(
        clientId: UUID,
        masterId: UUID,
        serviceId: UUID,
        status: String,
        startsAt: Instant,
    ) {
        jdbc.update(
            """
            INSERT INTO bookings
                (id, client_id, master_id, service_id, starts_at, ends_at, status,
                 service_price_snapshot_kopecks, deposit_percent_snapshot,
                 is_late_cancellation, payment_mode, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, 100000, 20, FALSE, 'DEPOSIT_PLUS_CASH', now(), now())
            """.trimIndent(),
            UUID.randomUUID(), clientId, masterId, serviceId,
            java.sql.Timestamp.from(startsAt),
            java.sql.Timestamp.from(startsAt.plusSeconds(3600)),
            status,
        )
    }
}
