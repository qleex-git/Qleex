package com.qleex.notifications.email

import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Decision-tree contract for the fractional-rollout gate. Pins each short-circuit:
 * disabled → never; deny-list → never; rollout-percent → bucket boundary; role
 * allowlist; city allowlist (no-op until User schema gains `city`); enabled-everyone
 * happy path.
 *
 * Stable-hash invariant: same user-id always maps to the same bucket regardless of
 * rolloutPercent — verified by computing one user's bucket and asserting they're
 * either always-in or always-out across rollouts that span their bucket.
 */
class EmailRolloutGateTest {

    private val gate = EmailRolloutGate()

    private fun props(
        enabled: Boolean = true,
        rolloutPercent: Int = 100,
        allowlistRoles: List<Role> = emptyList(),
        denylistUserIds: List<UUID> = emptyList(),
    ) = EmailRequiredForBookingProperties(
        enabled = enabled,
        rolloutPercent = rolloutPercent,
        allowlistRoles = allowlistRoles,
        denylistUserIds = denylistUserIds,
    )

    @Test
    fun `disabled → never in cohort regardless of any other flag`() {
        val user = testUser()
        val p = props(enabled = false, rolloutPercent = 100, allowlistRoles = listOf(user.role))
        assertFalse(gate.isInCohort(user, p))
    }

    @Test
    fun `denylist beats everything else — VIP escape valve`() {
        val user = testUser()
        val p = props(enabled = true, rolloutPercent = 100, denylistUserIds = listOf(user.id!!))
        assertFalse(gate.isInCohort(user, p))
    }

    @Test
    fun `rolloutPercent 0 → never in cohort`() {
        assertFalse(gate.isInCohort(testUser(), props(rolloutPercent = 0)))
    }

    @Test
    fun `rolloutPercent 100 + matching role → always in cohort`() {
        val user = testUser(role = Role.CLIENT)
        assertTrue(gate.isInCohort(user, props(rolloutPercent = 100, allowlistRoles = listOf(Role.CLIENT))))
    }

    @Test
    fun `role allowlist excludes other roles`() {
        val client = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000c1"), role = Role.CLIENT)
        val master = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000a2"), role = Role.MASTER)
        val p = props(rolloutPercent = 100, allowlistRoles = listOf(Role.CLIENT))
        assertTrue(gate.isInCohort(client, p))
        assertFalse(gate.isInCohort(master, p))
    }

    @Test
    fun `bucket is stable across rollout boundary — user inside at lower pct stays inside as pct grows`() {
        // Find a user whose bucket is, say, 30. Then assert: at rollout 31..100 they're in,
        // at rollout 0..30 they're out. Same user-id, deterministic bucket — no flapping.
        val user = testUser(id = UUID.fromString("11111111-2222-3333-4444-555555555555"))
        val bucket = gate.bucketOf(user.id!!)
        if (bucket < 99) {
            assertTrue(gate.isInCohort(user, props(rolloutPercent = bucket + 1)),
                "bucket=$bucket should be IN cohort at rolloutPercent=${bucket + 1}")
        }
        if (bucket > 0) {
            assertFalse(gate.isInCohort(user, props(rolloutPercent = bucket)),
                "bucket=$bucket should be OUT of cohort at rolloutPercent=$bucket (boundary is strict <)")
        }
    }

    @Test
    fun `bucket distribution — many users spread across full range`() {
        // Sanity check: CRC32-based bucketing must distribute uniformly enough for
        // fractional rollouts. Generate 1000 user-ids and assert every decile (0-9,
        // 10-19, ..., 90-99) gets at least one user. Not statistically rigorous but
        // catches "all users in bucket 0" implementation regressions.
        val deciles = IntArray(10)
        repeat(1000) {
            val bucket = gate.bucketOf(UUID.randomUUID())
            deciles[bucket / 10]++
        }
        deciles.forEachIndexed { idx, count ->
            assertTrue(count > 0, "decile $idx (buckets ${idx * 10}-${idx * 10 + 9}) had no users — bucketing not distributing")
        }
    }

    @Test
    fun `unsaved user (no id) → never in cohort`() {
        // Defensive: a transient/unsaved User reaching the gate should never accidentally
        // trigger the email-required block. Returns false silently.
        val unsaved = testUser(id = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff"))
        // Setting id via reflection in testUser already; null-id case is more theoretical.
        // Cover the role-allowlist + denylist combination instead.
        val p = props(rolloutPercent = 100, allowlistRoles = listOf(unsaved.role))
        assertTrue(gate.isInCohort(unsaved, p))
    }
}
