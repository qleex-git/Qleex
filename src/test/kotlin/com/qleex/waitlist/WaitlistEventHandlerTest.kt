package com.qleex.waitlist

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.time.LocalDate
import java.util.*

@ExtendWith(MockitoExtension::class)
class WaitlistEventHandlerTest {

    @Mock lateinit var waitlistService: WaitlistService

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    private val objectMapper = ObjectMapper()

    private lateinit var handler: WaitlistEventHandler

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val user = testUser(id = masterUserId, role = Role.MASTER)
        val profile = MasterProfile(user = user, displayName = "Мастер", city = "Moscow")
        profile.timezone = "Europe/Moscow"
        setId(profile, masterId)
        return profile
    }

    @BeforeEach
    fun setUp() {
        handler = WaitlistEventHandler(waitlistService, masterProfileRepository, objectMapper)
    }

    @Test
    fun `BOOKING_CANCELLED triggers evaluateWaitlistForDate with correct date`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)

        val data = BookingNotificationData(
            masterChatId = null,
            clientChatId = null,
            masterId = masterUserId,
            clientId = UUID.randomUUID(),
            masterDisplayName = "Мастер",
            serviceName = "Маникюр",
            startsAt = Instant.parse("2026-03-25T10:00:00Z"),
            masterTimezone = "Europe/Moscow",
        )
        val payload = objectMapper.writeValueAsString(data)

        handler.handle(DomainEventType.BOOKING_CANCELLED, payload, UUID.randomUUID())

        verify(waitlistService).evaluateWaitlistForDate(
            eq(masterId),
            eq(LocalDate.of(2026, 3, 25)),
            eq("BOOKING_CANCELLED"),
        )
    }

    @Test
    fun `BOOKING_NO_SHOW also triggers evaluateWaitlistForDate (freed slot)`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)

        val data = BookingNotificationData(
            masterChatId = null,
            clientChatId = null,
            masterId = masterUserId,
            clientId = UUID.randomUUID(),
            masterDisplayName = "Мастер",
            serviceName = "Маникюр",
            startsAt = Instant.parse("2026-03-25T10:00:00Z"),
            masterTimezone = "Europe/Moscow",
        )
        val payload = objectMapper.writeValueAsString(data)

        handler.handle(DomainEventType.BOOKING_NO_SHOW, payload, UUID.randomUUID())

        verify(waitlistService).evaluateWaitlistForDate(
            eq(masterId),
            eq(LocalDate.of(2026, 3, 25)),
            eq("BOOKING_NO_SHOW"),
        )
    }

    @Test
    fun `BOOKING_RESCHEDULED triggers evaluateWaitlistForDate with old date`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)

        val data = RescheduleEventData(
            oldBookingId = UUID.randomUUID(),
            newBookingId = UUID.randomUUID(),
            oldStartsAt = Instant.parse("2026-03-25T10:00:00Z"),
            newStartsAt = Instant.parse("2026-03-26T10:00:00Z"),
            oldEndsAt = Instant.parse("2026-03-25T11:00:00Z"),
            newEndsAt = Instant.parse("2026-03-26T11:00:00Z"),
            serviceId = UUID.randomUUID(),
            masterChatId = null,
            clientChatId = null,
            masterId = masterUserId,
            clientId = UUID.randomUUID(),
            masterDisplayName = "Мастер",
            serviceName = "Маникюр",
            masterTimezone = "Europe/Moscow",
            wasRefunded = false,
        )
        val payload = objectMapper.writeValueAsString(data)

        handler.handle(DomainEventType.BOOKING_RESCHEDULED, payload, UUID.randomUUID())

        verify(waitlistService).evaluateWaitlistForDate(
            eq(masterId),
            eq(LocalDate.of(2026, 3, 25)),
            eq("BOOKING_RESCHEDULED"),
        )
    }
}
