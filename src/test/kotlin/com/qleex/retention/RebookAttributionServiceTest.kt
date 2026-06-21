package com.qleex.retention

import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.retention.entity.RetentionReminder
import com.qleex.retention.enums.ReminderStatus
import com.qleex.retention.enums.ReminderTriggerType
import com.qleex.retention.repository.RetentionReminderRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RebookAttributionServiceTest {

    @Mock lateinit var reminderRepository: RetentionReminderRepository

    private val clock = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC)
    private val props = RebookProperties() // attributionWindowDays = 30
    private lateinit var service: RebookAttributionService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val reminderId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    @BeforeEach
    fun setUp() {
        service = RebookAttributionService(reminderRepository, props, SimpleMeterRegistry(), clock)
        lenient().whenever(reminderRepository.save(any<RetentionReminder>())).thenAnswer { it.arguments[0] }
    }

    private fun dispatchedReminder(): RetentionReminder {
        val master = MasterProfile(user = testUser(id = masterUserId, role = Role.MASTER), displayName = "M", city = "Moscow", timezone = "UTC")
        TestIdHelper.setId(master, masterId)
        return RetentionReminder(
            client = testUser(id = clientId),
            master = master,
            triggerType = ReminderTriggerType.SMART_REBOOK,
            status = ReminderStatus.DISPATCHED,
            overdueDays = 30,
            dispatchedAt = Instant.parse("2026-05-20T10:00:00Z"),
        ).also { TestIdHelper.setId(it, reminderId) }
    }

    @Test
    fun `markConverted credits the attributable reminder with the booking`() {
        val reminder = dispatchedReminder()
        whenever(reminderRepository.findAttributable(eq(clientId), eq(masterId), any(), any())).thenReturn(listOf(reminder))

        service.markConverted(clientId, masterId, bookingId)

        assertEquals(bookingId, reminder.convertedBookingId)
        assertEquals(Instant.now(clock), reminder.convertedAt)
        verify(reminderRepository).save(reminder)
    }

    @Test
    fun `markConverted is a no-op when no attributable reminder exists`() {
        whenever(reminderRepository.findAttributable(any(), any(), any(), any())).thenReturn(emptyList())

        service.markConverted(clientId, masterId, bookingId)

        verify(reminderRepository, never()).save(any<RetentionReminder>())
    }

    @Test
    fun `markConverted queries with windowStart = now minus attributionWindowDays`() {
        whenever(reminderRepository.findAttributable(any(), any(), any(), any())).thenReturn(emptyList())

        service.markConverted(clientId, masterId, bookingId)

        val expectedWindowStart = Instant.now(clock).minus(props.attributionWindowDays.toLong(), ChronoUnit.DAYS)
        verify(reminderRepository).findAttributable(eq(clientId), eq(masterId), eq(expectedWindowStart), any())
    }
}
