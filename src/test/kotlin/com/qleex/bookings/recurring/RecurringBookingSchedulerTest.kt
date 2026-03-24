package com.qleex.bookings.recurring

import com.qleex.bookings.recurring.entity.RecurringBooking
import com.qleex.bookings.recurring.enums.RecurringBookingStatus
import com.qleex.bookings.recurring.repository.RecurringBookingRepository
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.*
import java.util.*

@ExtendWith(MockitoExtension::class)
class RecurringBookingSchedulerTest {

    @Mock lateinit var recurringBookingService: RecurringBookingService
    @Mock lateinit var recurringBookingRepository: RecurringBookingRepository
    @Mock lateinit var executor: ScheduledJobExecutor

    private lateinit var scheduler: RecurringBookingScheduler

    private val fixedClock = Clock.fixed(Instant.parse("2026-03-15T08:00:00Z"), ZoneOffset.UTC)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
    private val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.CLIENT)

    private fun testSeries(id: UUID): RecurringBooking {
        val master = MasterProfile(user = masterUser, displayName = "M", city = "Moscow", timezone = "UTC")
        setId(master, UUID.fromString("00000000-0000-0000-0000-000000000010"))
        val service = MasterService(master = master, name = "Cut", priceKopecks = 100000, durationMinutes = 60)
        setId(service, UUID.fromString("00000000-0000-0000-0000-000000000020"))
        val s = RecurringBooking(
            client = clientUser, master = master, service = service,
            intervalWeeks = 2, dayOfWeek = DayOfWeek.MONDAY,
            preferredTime = LocalTime.of(10, 0), masterTimezone = "UTC",
            nextOccurrenceDate = LocalDate.of(2026, 3, 16),
        )
        setId(s, id)
        return s
    }

    @BeforeEach
    fun setUp() {
        scheduler = RecurringBookingScheduler(
            recurringBookingService, recurringBookingRepository, executor, fixedClock,
        )
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
    }

    @Test
    fun `processes batch of series`() {
        val s1 = testSeries(UUID.fromString("00000000-0000-0000-0000-000000000051"))
        val s2 = testSeries(UUID.fromString("00000000-0000-0000-0000-000000000052"))

        whenever(recurringBookingRepository.findActiveReadyToGenerate(any(), any()))
            .thenReturn(listOf(s1, s2))

        scheduler.generate()

        verify(recurringBookingService).processSeriesGeneration(s1)
        verify(recurringBookingService).processSeriesGeneration(s2)
    }

    @Test
    fun `individual failure does not block others`() {
        val s1 = testSeries(UUID.fromString("00000000-0000-0000-0000-000000000051"))
        val s2 = testSeries(UUID.fromString("00000000-0000-0000-0000-000000000052"))

        whenever(recurringBookingRepository.findActiveReadyToGenerate(any(), any()))
            .thenReturn(listOf(s1, s2))
        whenever(recurringBookingService.processSeriesGeneration(s1))
            .thenThrow(RuntimeException("fail"))

        scheduler.generate()

        verify(recurringBookingService).processSeriesGeneration(s2)
    }
}
