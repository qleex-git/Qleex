package com.qleex.integration

import com.qleex.notifications.transport.postbox.NotificationEmailWebhookDedup
import com.qleex.notifications.transport.postbox.NotificationEmailWebhookDedupRepository
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pins invariant 2 of `~/.claude/plans/wobbly-popping-parasol.md`:
 *
 * > Webhook events with invalid HMAC or replay are dropped before any state change.
 *
 * `PostboxWebhookControllerTest` + `PostboxWebhookSignatureTest` cover the unit-level
 * behavior — controller branches, signature parsing, dedup-then-mutate ordering. This
 * test pins the **DB-level** half of the contract that the unit tests can't exercise
 * with mocks:
 *
 *  - The dedup PK on `event_key` is enforced by Postgres, not just by the controller's
 *    "check then save" race window. Two simultaneous saves of the same key → exactly one
 *    succeeds, the other gets `DataIntegrityViolationException`. The controller's catch
 *    turns that into HTTP 204 with no work done.
 *  - The 7-day TTL on `cleanup_after` works: rows with `cleanup_after < now()` are
 *    deletable in bulk; rows still in window are NOT deleted.
 *  - Cleanup leaves still-in-window rows alone — guards against an off-by-one that would
 *    purge dedup rows still needed for legitimate replay during Postbox's retry window.
 *
 * Why integration vs unit: the JPA unique-constraint behavior + `DELETE ... WHERE
 * cleanup_after < :cutoff` parameter binding both depend on the real Postgres driver +
 * Flyway schema. A mocked `JpaRepository` won't catch a column-name typo or an
 * accidentally-relaxed constraint.
 */
class PostboxWebhookIdempotencyTest : AbstractIntegrationTest() {

    @Autowired
    private lateinit var repository: NotificationEmailWebhookDedupRepository

    @AfterEach
    fun cleanup() {
        repository.deleteAll()
    }

    @Test
    fun `duplicate eventKey rejected by PK constraint`() {
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val key = "postbox-msg-001:Bounce:${occurredAt.toEpochMilli()}"

        repository.save(row(key, occurredAt))

        // Second save of identical key violates the PK. The controller catches this and
        // returns 204; here we just assert the DB stops the write.
        assertThrows<DataIntegrityViolationException> {
            repository.saveAndFlush(row(key, occurredAt))
        }

        assertEquals(1, repository.count(), "exactly one row should survive the dedup")
    }

    @Test
    fun `concurrent saves of same eventKey — exactly one survives`() {
        // Two threads racing on the same key. The DB PK constraint serialises and
        // exactly one INSERT wins; the loser's transaction rolls back. This is the
        // failure mode the controller relies on for at-most-once event processing
        // when the Cloud Function bridge replays a YDS event during retry.
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val key = "postbox-msg-race:Bounce:${occurredAt.toEpochMilli()}"

        val attempts = 8
        val winners = AtomicInteger(0)
        val losers = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(attempts)
        val gate = CountDownLatch(1)
        val done = CountDownLatch(attempts)

        repeat(attempts) {
            pool.submit {
                gate.await()
                try {
                    repository.saveAndFlush(row(key, occurredAt))
                    winners.incrementAndGet()
                } catch (e: DataIntegrityViolationException) {
                    losers.incrementAndGet()
                } finally {
                    done.countDown()
                }
            }
        }

        gate.countDown() // release all threads at once
        assertTrue(done.await(10, TimeUnit.SECONDS), "concurrent saves did not finish in 10s")
        pool.shutdown()

        assertEquals(1, winners.get(), "exactly one INSERT must win the race")
        assertEquals(attempts - 1, losers.get(), "all other attempts must fail with DataIntegrityViolationException")
        assertEquals(1, repository.count())
    }

    @Test
    fun `different eventKeys do NOT collide — bounce + complaint + delivery for same message`() {
        // Same providerMessageId across different eventTypes must all be allowed.
        // The eventKey embeds eventType + epochMs so each Postbox event-type-instance
        // gets its own row even when they share the underlying email.
        val occurredAt = Instant.parse("2026-05-09T12:00:00Z")
        val messageId = "postbox-msg-multi"

        repository.save(row("$messageId:Bounce:${occurredAt.toEpochMilli()}", occurredAt, eventType = "Bounce"))
        repository.save(row("$messageId:Complaint:${occurredAt.toEpochMilli()}", occurredAt, eventType = "Complaint"))
        repository.save(row("$messageId:Delivery:${occurredAt.toEpochMilli()}", occurredAt, eventType = "Delivery"))

        assertEquals(3, repository.count())
    }

    @Test
    fun `deleteExpired removes rows past TTL`() {
        val now = Instant.parse("2026-05-09T12:00:00Z")
        // Six rows: 3 expired (cleanup_after before now), 3 fresh (cleanup_after after now).
        repository.save(row("k1", now.minusSeconds(8 * 24 * 3600), cleanupAfter = now.minusSeconds(60)))
        repository.save(row("k2", now.minusSeconds(8 * 24 * 3600), cleanupAfter = now.minusSeconds(3600)))
        repository.save(row("k3", now.minusSeconds(7 * 24 * 3600), cleanupAfter = now.minusSeconds(1)))
        repository.save(row("k4", now, cleanupAfter = now.plusSeconds(60)))
        repository.save(row("k5", now, cleanupAfter = now.plusSeconds(7 * 24 * 3600)))
        repository.save(row("k6", now, cleanupAfter = now.plusSeconds(7 * 24 * 3600)))

        val deleted = repository.deleteExpired(now)

        assertEquals(3, deleted, "exactly the 3 rows past TTL must be deleted")
        assertEquals(3, repository.count(), "the 3 fresh rows must survive")
        assertTrue(repository.findById("k4").isPresent)
        assertTrue(repository.findById("k5").isPresent)
        assertTrue(repository.findById("k6").isPresent)
    }

    @Test
    fun `deleteExpired with boundary cutoff is exclusive on equal`() {
        // The query uses `cleanup_after < :cutoff` (strict <). A row with cleanup_after
        // EXACTLY equal to now must NOT be deleted — guards against an over-aggressive
        // change to `<=` that would purge events still inside the Postbox retry window
        // by a single tick.
        val now = Instant.parse("2026-05-09T12:00:00Z")
        repository.save(row("equal", now, cleanupAfter = now))

        val deleted = repository.deleteExpired(now)

        assertEquals(0, deleted)
        assertEquals(1, repository.count())
    }

    private fun row(
        key: String,
        occurredAt: Instant,
        eventType: String = "Bounce",
        cleanupAfter: Instant = occurredAt.plusSeconds(7 * 24 * 3600),
    ) = NotificationEmailWebhookDedup(
        eventKey = key,
        providerMessageId = key.substringBefore(":"),
        eventType = eventType,
        occurredAt = occurredAt,
        cleanupAfter = cleanupAfter,
    )
}
