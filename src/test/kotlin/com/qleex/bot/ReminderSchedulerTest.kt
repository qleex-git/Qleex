package com.qleex.bot

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class ReminderSchedulerTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var clientNoteRepository: com.qleex.clientnotes.ClientNoteRepository

    // Audit-2026-05-09 Phase 3 (B3): publish*Reminder*h moved into a separate
    // @Service [ReminderPublisher] so @Transactional works through the proxied
    // bean reference (self-invocation bypasses Spring AOP). Test now verifies
    // calls land on the publisher; transactional save+publish atomicity has
    // its own dedicated unit at ReminderPublisherTest.
    @Mock lateinit var reminderPublisher: ReminderPublisher

    @Mock lateinit var executor: ScheduledJobExecutor

    private val fixedClock: Clock = Clock.fixed(Instant.parse("2026-03-15T10:00:00Z"), ZoneOffset.UTC)
    private lateinit var scheduler: ReminderScheduler

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testBooking(): Booking {
        val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER, telegramClientChatId = 100L)
        val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT, telegramClientChatId = 200L)
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        val service = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(service, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        val booking = Booking(
            client = clientUser, master = master, service = service,
            startsAt = Instant.now().plusSeconds(24 * 3600),
            endsAt = Instant.now().plusSeconds(25 * 3600),
            status = BookingStatus.CONFIRMED,
        )
        setId(booking, UUID.fromString("00000000-0000-0000-0000-000000000040"))
        return booking
    }

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = ReminderScheduler(bookingRepository, clientNoteRepository, reminderPublisher, executor, fixedClock)
        lenient().whenever(clientNoteRepository.findAllByMasterIdAndClientIdIn(any(), any())).thenReturn(emptyList())
        lenient().whenever(bookingRepository.findLastMasterNoteByClientIdsAndMaster(any(), any())).thenReturn(emptyList())
    }

    // --- send24hReminders ---

    @Test
    fun `send24hReminders delegates to publisher per booking`() {
        val booking = testBooking()
        whenever(bookingRepository.findNeedingReminder24h(any(), any(), any(), any())).thenReturn(listOf(booking))

        scheduler.send24hReminders()

        verify(reminderPublisher).publishReminder24h(eq(booking), any(), any())
    }

    @Test
    fun `send24hReminders does nothing when no bookings`() {
        whenever(bookingRepository.findNeedingReminder24h(any(), any(), any(), any())).thenReturn(emptyList())

        scheduler.send24hReminders()

        verify(reminderPublisher, never()).publishReminder24h(any(), any(), any())
    }

    // --- send1hReminders ---

    @Test
    fun `send1hReminders delegates to publisher per booking`() {
        val booking = testBooking()
        whenever(bookingRepository.findNeedingReminder1h(any(), any(), any(), any())).thenReturn(listOf(booking))

        scheduler.send1hReminders()

        verify(reminderPublisher).publishReminder1h(eq(booking), any(), any())
    }

    @Test
    fun `send1hReminders does nothing when no bookings`() {
        whenever(bookingRepository.findNeedingReminder1h(any(), any(), any(), any())).thenReturn(emptyList())

        scheduler.send1hReminders()

        verify(reminderPublisher, never()).publishReminder1h(any(), any(), any())
    }

    @Test
    fun `send24hReminders processes multiple bookings`() {
        val b1 = testBooking()
        val b2 = testBooking().also { setId(it, UUID.randomUUID()) }
        whenever(bookingRepository.findNeedingReminder24h(any(), any(), any(), any())).thenReturn(listOf(b1, b2))

        scheduler.send24hReminders()

        verify(reminderPublisher, times(2)).publishReminder24h(any(), any(), any())
    }
}
