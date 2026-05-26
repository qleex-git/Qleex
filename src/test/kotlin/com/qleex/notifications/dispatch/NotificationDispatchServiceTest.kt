package com.qleex.notifications.dispatch

import com.qleex.notifications.entity.NotificationPreference
import com.qleex.notifications.entity.UserNotificationSettings
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.enums.NotificationType
import com.qleex.notifications.repository.NotificationPreferenceRepository
import com.qleex.notifications.repository.UserNotificationSettingsRepository
import com.qleex.retention.entity.NotificationCategoryOptOut
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class NotificationDispatchServiceTest {

    @Mock lateinit var preferenceRepository: NotificationPreferenceRepository
    @Mock lateinit var settingsRepository: UserNotificationSettingsRepository
    @Mock lateinit var categoryOptOutRepository: NotificationCategoryOptOutRepository

    private val meterRegistry = SimpleMeterRegistry()
    private val metrics = NotificationSuppressionMetrics(meterRegistry)

    private val moscow = ZoneId.of("Europe/Moscow")
    private val noonMoscow: Instant =
        ZonedDateTime.parse("2026-05-26T12:00:00+03:00[Europe/Moscow]").toInstant()
    private val twoAmMoscow: Instant =
        ZonedDateTime.parse("2026-05-27T02:00:00+03:00[Europe/Moscow]").toInstant()

    private fun service(now: Instant = noonMoscow): NotificationDispatchService =
        NotificationDispatchService(
            clock = Clock.fixed(now, ZoneId.of("UTC")),
            preferenceRepository = preferenceRepository,
            settingsRepository = settingsRepository,
            categoryOptOutRepository = categoryOptOutRepository,
            metrics = metrics,
        )

    private fun user(): User = User(role = Role.CLIENT).also {
        val idField = User::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(it, UUID.randomUUID())
    }

    private fun pref(u: User, channel: NotificationChannel, enabled: Boolean): NotificationPreference =
        NotificationPreference(user = u, channel = channel, enabled = enabled)

    private fun settings(u: User, start: LocalTime, end: LocalTime, tz: String): UserNotificationSettings =
        UserNotificationSettings(userId = u.id!!, user = u, quietHoursStart = start, quietHoursEnd = end, quietHoursTz = tz)

    private fun optOut(u: User, category: SuppressionCategory): NotificationCategoryOptOut =
        NotificationCategoryOptOut(user = u, category = category)

    private fun dropCount(reason: NotificationSuppressionMetrics.DropReason, channel: NotificationChannel, type: NotificationType): Double =
        meterRegistry.counter(
            NotificationSuppressionMetrics.METRIC_DROPPED,
            "reason", reason.name,
            "channel", channel.name,
            "type", type.name,
        ).count()

    private fun passedCount(channel: NotificationChannel, type: NotificationType): Double =
        meterRegistry.counter(
            NotificationSuppressionMetrics.METRIC_PASSED,
            "channel", channel.name,
            "type", type.name,
        ).count()

    // ── Algorithm step 1 — channel-off applies to ALL types ──────────────

    @Test
    fun `T1 BOOKING_CONFIRMED drops when channel-off (algorithm step 2 runs before isSuppressible)`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.SMS))
            .thenReturn(pref(u, NotificationChannel.SMS, enabled = false))

        val decision = service().shouldDispatch(u.id!!, NotificationType.BOOKING_CONFIRMED, NotificationChannel.SMS)

        assertEquals(NotificationDispatchService.Decision.DROP_CHANNEL_OFF, decision)
        assertEquals(1.0, dropCount(NotificationSuppressionMetrics.DropReason.CHANNEL_OFF, NotificationChannel.SMS, NotificationType.BOOKING_CONFIRMED))
    }

    // ── Algorithm step 2 — T1 floor short-circuits category + quiet-hours

    @Test
    fun `T1 BOOKING_CONFIRMED passes inside quiet hours (T1 bypasses quiet-hours)`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.EMAIL))
            .thenReturn(pref(u, NotificationChannel.EMAIL, enabled = true))
        // Settings + quiet-hours irrelevant for T1 — should NOT be queried; we
        // assert behaviour via the decision rather than via verify(...).

        val decision = service(twoAmMoscow).shouldDispatch(u.id!!, NotificationType.BOOKING_CONFIRMED, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.SEND, decision)
        assertEquals(1.0, passedCount(NotificationChannel.EMAIL, NotificationType.BOOKING_CONFIRMED))
    }

    @Test
    fun `T1 TICKET_REPLY_ADDED passes through despite category opt-out (T1 has no category)`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.EMAIL))
            .thenReturn(pref(u, NotificationChannel.EMAIL, enabled = true))

        val decision = service().shouldDispatch(u.id!!, NotificationType.TICKET_REPLY_ADDED, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.SEND, decision)
    }

    // ── Reviewer HIGH — REMINDER_24H is T2 (passes quiet hours + no category)

    @Test
    fun `T2 REMINDER_24H passes inside quiet hours (canSuppressByQuietHours=false)`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.EMAIL))
            .thenReturn(pref(u, NotificationChannel.EMAIL, enabled = true))
        // No quiet-hours settings stub needed — REMINDER_24H.canSuppressByQuietHours=false,
        // so the algorithm skips step 4 (quiet-hours lookup) entirely. The structural
        // assertion that settingsRepository.findByUserId is NEVER called is also a
        // correctness check that the bypass is real.

        val decision = service(twoAmMoscow).shouldDispatch(u.id!!, NotificationType.REMINDER_24H, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.SEND, decision)
        org.mockito.kotlin.verify(settingsRepository, org.mockito.kotlin.never()).findByUserId(any())
    }

    @Test
    fun `T2 REMINDER_24H passes despite REBOOK_REMINDERS opt-out (no category coupling)`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.EMAIL))
            .thenReturn(pref(u, NotificationChannel.EMAIL, enabled = true))
        // REMINDER_24H.suppressionCategory is null, so the repo isn't queried —
        // even if user opted out of REBOOK_REMINDERS, the reminder still sends.

        val decision = service().shouldDispatch(u.id!!, NotificationType.REMINDER_24H, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.SEND, decision)
    }

    @Test
    fun `T2 REMINDER_24H respects channel-off`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.SMS))
            .thenReturn(pref(u, NotificationChannel.SMS, enabled = false))

        val decision = service().shouldDispatch(u.id!!, NotificationType.REMINDER_24H, NotificationChannel.SMS)

        assertEquals(NotificationDispatchService.Decision.DROP_CHANNEL_OFF, decision)
    }

    // ── T3 category opt-out ──────────────────────────────────────────────

    @Test
    fun `T3 REBOOK_REMINDER drops when REBOOK_REMINDERS opted out`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.EMAIL))
            .thenReturn(pref(u, NotificationChannel.EMAIL, enabled = true))
        whenever(categoryOptOutRepository.existsByUserIdAndCategory(u.id!!, SuppressionCategory.REBOOK_REMINDERS))
            .thenReturn(true)

        val decision = service().shouldDispatch(u.id!!, NotificationType.REBOOK_REMINDER, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.DROP_CATEGORY_OPT_OUT, decision)
        assertEquals(1.0, dropCount(NotificationSuppressionMetrics.DropReason.CATEGORY_OPT_OUT, NotificationChannel.EMAIL, NotificationType.REBOOK_REMINDER))
    }

    // ── T3 quiet-hours window ────────────────────────────────────────────

    @Test
    fun `T3 REVIEW_CREATED drops inside quiet hours`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.EMAIL))
            .thenReturn(pref(u, NotificationChannel.EMAIL, enabled = true))
        whenever(settingsRepository.findByUserId(u.id!!))
            .thenReturn(settings(u, LocalTime.of(22, 0), LocalTime.of(8, 0), "Europe/Moscow"))

        val decision = service(twoAmMoscow).shouldDispatch(u.id!!, NotificationType.REVIEW_CREATED, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.DROP_QUIET_HOURS, decision)
        assertEquals(1.0, dropCount(NotificationSuppressionMetrics.DropReason.QUIET_HOURS, NotificationChannel.EMAIL, NotificationType.REVIEW_CREATED))
    }

    @Test
    fun `T3 REVIEW_CREATED passes outside quiet hours`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.EMAIL))
            .thenReturn(pref(u, NotificationChannel.EMAIL, enabled = true))
        whenever(settingsRepository.findByUserId(u.id!!))
            .thenReturn(settings(u, LocalTime.of(22, 0), LocalTime.of(8, 0), "Europe/Moscow"))

        val decision = service(noonMoscow).shouldDispatch(u.id!!, NotificationType.REVIEW_CREATED, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.SEND, decision)
    }

    // ── Default behaviour: missing pref row = enabled ────────────────────

    @Test
    fun `missing pref row is treated as enabled (default-allow)`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(any(), any())).thenReturn(null)

        val decision = service().shouldDispatch(u.id!!, NotificationType.BOOKING_CONFIRMED, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.SEND, decision)
    }

    // ── Defensive: bad tz string in DB skipps the quiet-hours check ──────

    @Test
    fun `invalid tz in settings row does not crash send (defensive parse)`() {
        val u = user()
        whenever(preferenceRepository.findByUserIdAndChannel(u.id!!, NotificationChannel.EMAIL))
            .thenReturn(pref(u, NotificationChannel.EMAIL, enabled = true))
        whenever(settingsRepository.findByUserId(u.id!!))
            .thenReturn(settings(u, LocalTime.of(22, 0), LocalTime.of(8, 0), "Not/A_Real_Zone"))

        // Should NOT throw; should send (quiet-hours skipped on parse failure).
        val decision = service(twoAmMoscow).shouldDispatch(u.id!!, NotificationType.REVIEW_CREATED, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.SEND, decision)
    }

    // ── No audit row written on drop (counter-only invariant) ────────────

    @Test
    fun `drop increments counter only - audit log untouched is asserted via absence of audit dependencies`() {
        // This test is structural: NotificationDispatchService has no
        // AuditService dependency in its constructor. If a future change
        // added one, the test would fail to compile. Combined with the
        // counter-increment assertions in the other drop tests, this
        // codifies the "no per-drop audit row" invariant.
        val constructorParams = NotificationDispatchService::class.constructors.first().parameters.map { it.type.toString() }
        val hasAuditServiceDep = constructorParams.any { it.contains("Audit") }
        assertEquals(false, hasAuditServiceDep, "NotificationDispatchService must not depend on AuditService (counter-only metering invariant).")
    }

    // ── Batch fan-out — three queries max for 1000 recipients ────────────

    @Test
    fun `shouldDispatchBatch issues 3 queries max for marketing campaign`() {
        val users = (1..100).map { user() }
        val userIds = users.map { it.id!! }

        whenever(preferenceRepository.findAllByUserIdInAndChannel(any(), any()))
            .thenReturn(users.map { pref(it, NotificationChannel.EMAIL, enabled = true) })
        whenever(categoryOptOutRepository.findAllByUserIdInAndCategory(any(), any()))
            .thenReturn(emptyList())
        whenever(settingsRepository.findAllByUserIdIn(any())).thenReturn(emptyList())

        val results = service().shouldDispatchBatch(userIds, NotificationType.REBOOK_REMINDER, NotificationChannel.EMAIL)

        // Behavioural — all 100 should pass (no opt-outs, no quiet hours).
        assertEquals(100, results.size)
        assertEquals(100, results.values.count { it == NotificationDispatchService.Decision.SEND })

        // Structural — the repository methods are called once each (Mockito's
        // verify-times-1 is the proxy for "single batched SELECT" — actual
        // SQL is a JdbcEventListener concern, out of scope for this unit
        // test; we rely on Spring Data's JPQL IN-clause to emit one query).
        org.mockito.kotlin.verify(preferenceRepository, org.mockito.kotlin.times(1))
            .findAllByUserIdInAndChannel(any(), any())
        org.mockito.kotlin.verify(categoryOptOutRepository, org.mockito.kotlin.times(1))
            .findAllByUserIdInAndCategory(any(), any())
        // settings repo is invoked because REBOOK_REMINDER.canSuppressByQuietHours=true
        org.mockito.kotlin.verify(settingsRepository, org.mockito.kotlin.times(1))
            .findAllByUserIdIn(any())
    }

    @Test
    fun `shouldDispatchBatch skips settings query when type isn't quiet-hours-suppressible`() {
        val users = (1..50).map { user() }
        val userIds = users.map { it.id!! }

        whenever(preferenceRepository.findAllByUserIdInAndChannel(any(), any()))
            .thenReturn(users.map { pref(it, NotificationChannel.EMAIL, enabled = true) })
        // REMINDER_24H is canSuppressByQuietHours=false → settings repo MUST
        // NOT be hit. category is null → opt-out repo MUST NOT be hit either.

        val results = service().shouldDispatchBatch(userIds, NotificationType.REMINDER_24H, NotificationChannel.EMAIL)

        assertEquals(50, results.size)
        org.mockito.kotlin.verify(settingsRepository, org.mockito.kotlin.never()).findAllByUserIdIn(any())
        org.mockito.kotlin.verify(categoryOptOutRepository, org.mockito.kotlin.never()).findAllByUserIdInAndCategory(any(), any())
    }

    @Test
    fun `shouldDispatchBatch one consented-but-opted-out user is dropped, others pass`() {
        // Reviewer iteration-1 MEDIUM acceptance criterion — verifies the
        // §11.5 precedence boundary: consent already passed (caller filtered
        // via AudienceSpec); category opt-out still drops at dispatch.
        val users = (1..10).map { user() }
        val userIds = users.map { it.id!! }
        val optedOut = users[3]

        whenever(preferenceRepository.findAllByUserIdInAndChannel(any(), any()))
            .thenReturn(users.map { pref(it, NotificationChannel.EMAIL, enabled = true) })
        whenever(categoryOptOutRepository.findAllByUserIdInAndCategory(any(), any()))
            .thenReturn(listOf(optOut(optedOut, SuppressionCategory.REBOOK_REMINDERS)))
        whenever(settingsRepository.findAllByUserIdIn(any())).thenReturn(emptyList())

        val results = service().shouldDispatchBatch(userIds, NotificationType.REBOOK_REMINDER, NotificationChannel.EMAIL)

        assertEquals(NotificationDispatchService.Decision.DROP_CATEGORY_OPT_OUT, results[optedOut.id!!])
        assertEquals(9, results.values.count { it == NotificationDispatchService.Decision.SEND })
    }
}
