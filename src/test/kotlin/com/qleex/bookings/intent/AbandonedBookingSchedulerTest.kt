package com.qleex.bookings.intent

import com.qleex.bookings.intent.entity.BookingIntent
import com.qleex.bookings.intent.enums.BookingIntentStatus
import com.qleex.bookings.intent.repository.BookingIntentRepository
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.redis.stubIncrementInWindow
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import java.time.Duration
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.*
import java.util.*
import org.springframework.data.redis.core.script.RedisScript

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class AbandonedBookingSchedulerTest {

    @Mock lateinit var intentRepository: BookingIntentRepository

    @Mock lateinit var intentService: BookingIntentService

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var timeBlockRepository: MasterTimeBlockRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var executor: ScheduledJobExecutor

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var suppressionRepository: NotificationCategoryOptOutRepository

    @Mock lateinit var valueOps: ValueOperations<String, String>

    private lateinit var scheduler: AbandonedBookingScheduler

    // Clock: 2026-03-23 12:00 UTC
    private val now = Instant.parse("2026-03-23T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val intentId = UUID.fromString("00000000-0000-0000-0000-000000000030")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testIntent(
        status: BookingIntentStatus = BookingIntentStatus.ACTIVE,
        notificationAttempts: Int = 0,
        createdAt: Instant = now.minus(Duration.ofMinutes(45)), // 45 min ago (> 30 min cutoff)
        desiredStart: Instant = now.plusSeconds(3600), // 1 hour in the future
    ): BookingIntent {
        val clientUser = testUser(id = clientId, role = Role.CLIENT, telegramClientChatId = 100L)
        val masterUser = testUser(id = masterUserId, role = Role.MASTER)
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = "UTC")
        setId(master, masterId)
        val svc = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(svc, serviceId)
        val intent = BookingIntent(
            client = clientUser, master = master, service = svc,
            desiredStart = desiredStart,
            status = status,
            createdAt = createdAt,
            notificationAttempts = notificationAttempts,
        )
        setId(intent, intentId)
        return intent
    }

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.get(any())).thenReturn(null) // no daily cap by default
        redisTemplate.stubIncrementInWindow(lenient = true) { _, _ -> 1L }

        scheduler = AbandonedBookingScheduler(
            intentRepository, intentService, bookingRepository, timeBlockRepository,
            outboxService, executor, redisTemplate, suppressionRepository, clock,
        )
    }

    @Test
    fun `processAbandoned notifies after 30min`() {
        val intent = testIntent()
        whenever(intentRepository.findByStatusAndCreatedAtBefore(any(), any(), any())).thenReturn(listOf(intent))
        whenever(suppressionRepository.existsByUserIdAndCategory(any(), any())).thenReturn(false)
        whenever(bookingRepository.countPersonalActiveBookingsForMasterOverlapping(any(), any(), any())).thenReturn(0L)
        whenever(timeBlockRepository.existsOverlapping(any(), any(), any())).thenReturn(false)
        whenever(intentService.claimForNotification(intent)).thenReturn(true)

        scheduler.processAbandoned()

        verify(outboxService).publish(argThat<DomainEvent> { this is DomainEvent.AbandonedBookingRecovery })
        verify(redisTemplate).execute(
            any<RedisScript<Long>>(),
            argThat<List<String>> { single().startsWith("abandoned-recovery:") },
            eq(Duration.ofHours(24).toMillis().toString()),
        )
    }

    @Test
    fun `processAbandoned expires unavailable slot`() {
        val intent = testIntent()
        whenever(intentRepository.findByStatusAndCreatedAtBefore(any(), any(), any())).thenReturn(listOf(intent))
        whenever(suppressionRepository.existsByUserIdAndCategory(any(), any())).thenReturn(false)
        whenever(bookingRepository.countPersonalActiveBookingsForMasterOverlapping(any(), any(), any())).thenReturn(1L) // overlap!
        whenever(timeBlockRepository.existsOverlapping(any(), any(), any())).thenReturn(false)

        scheduler.processAbandoned()

        verify(outboxService, never()).publish(any())
        verify(intentService).expireBatch(argThat { size == 1 })
    }

    @Test
    fun `processAbandoned skips already notified`() {
        val intent = testIntent(notificationAttempts = 1)
        whenever(intentRepository.findByStatusAndCreatedAtBefore(any(), any(), any())).thenReturn(listOf(intent))

        scheduler.processAbandoned()

        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `processAbandoned respects daily cap`() {
        val intent = testIntent()
        whenever(intentRepository.findByStatusAndCreatedAtBefore(any(), any(), any())).thenReturn(listOf(intent))
        whenever(suppressionRepository.existsByUserIdAndCategory(any(), any())).thenReturn(false)
        whenever(valueOps.get(any())).thenReturn("3") // at cap

        scheduler.processAbandoned()

        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `processAbandoned respects suppression`() {
        val intent = testIntent()
        whenever(intentRepository.findByStatusAndCreatedAtBefore(any(), any(), any())).thenReturn(listOf(intent))
        whenever(suppressionRepository.existsByUserIdAndCategory(clientId, SuppressionCategory.ABANDONED_BOOKING)).thenReturn(true)

        scheduler.processAbandoned()

        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `cleanupStale expires 24h old intents`() {
        val staleActive = testIntent(createdAt = now.minus(Duration.ofHours(25)))
        val staleNotified = testIntent(status = BookingIntentStatus.NOTIFIED, createdAt = now.minus(Duration.ofHours(25)))
        setId(staleNotified, UUID.fromString("00000000-0000-0000-0000-000000000031"))
        whenever(intentRepository.findStaleOpen(any(), any(), any())).thenReturn(listOf(staleActive, staleNotified))

        scheduler.cleanupStale()

        verify(intentService).expireBatch(argThat { size == 2 })
    }
}
