package com.qleex.waitlist

import com.qleex.bookings.SlotEngine
import com.qleex.bookings.dto.SlotDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.repository.WaitlistEntryRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.*
import java.util.*

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class WaitlistMatchingServiceTest {

    @Mock lateinit var waitlistRepository: WaitlistEntryRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var timeBlockRepository: com.qleex.masters.repository.MasterTimeBlockRepository

    @Mock lateinit var slotEngine: SlotEngine

    @Mock private lateinit var recurringBreakExpander: com.qleex.masters.RecurringBreakExpander

    private val clock = Clock.fixed(Instant.parse("2026-03-22T10:00:00Z"), ZoneId.of("UTC"))

    private lateinit var matchingService: WaitlistMatchingService

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val date = LocalDate.of(2026, 3, 25) // Wednesday

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Мастер", city = "Moscow")
        profile.timezone = "Europe/Moscow"
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(): MasterService {
        val profile = testMasterProfile()
        val svc = MasterService(master = profile, name = "Маникюр", priceKopecks = 200000, durationMinutes = 60)
        setId(svc, serviceId)
        return svc
    }

    private fun testEntry(
        clientId: UUID = UUID.randomUUID(),
        timeFrom: LocalTime? = null,
        timeTo: LocalTime? = null,
        createdAt: Instant = Instant.parse("2026-03-20T10:00:00Z"),
    ): WaitlistEntry {
        val client = testUser(id = clientId, role = Role.CLIENT)
        val profile = testMasterProfile()
        val svc = testMasterService()
        val entry = WaitlistEntry(
            client = client, master = profile, service = svc,
            desiredDate = date,
            desiredTimeFrom = timeFrom, desiredTimeTo = timeTo,
            expiresAt = Instant.now(),
            createdAt = createdAt,
        )
        setId(entry, UUID.randomUUID())
        return entry
    }

    @BeforeEach
    fun setUp() {
        matchingService = WaitlistMatchingService(
            waitlistRepository, masterProfileRepository, masterServiceRepository,
            masterScheduleRepository, masterScheduleExceptionRepository,
            bookingRepository, timeBlockRepository, slotEngine, recurringBreakExpander, clock,
        )
    }

    private fun setupCommonMocks(entries: List<WaitlistEntry>, slotsResult: List<SlotDto>) {
        val profile = testMasterProfile()
        val svc = testMasterService()

        whenever(waitlistRepository.findAllByMasterIdAndDesiredDateAndStatusOrderByCreatedAtAsc(
            eq(masterId), eq(date), eq(WaitlistEntryStatus.ACTIVE),
        )).thenReturn(entries)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(bookingRepository.findPersonalNonCancelledForMasterOnDay(eq(masterId), any(), any(), eq(BookingStatus.CANCELLED)))
            .thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterScheduleExceptionRepository.findByMasterIdAndExceptionDate(eq(masterId), eq(date))).thenReturn(null)
        whenever(masterServiceRepository.findById(serviceId)).thenReturn(Optional.of(svc))
        whenever(slotEngine.findSlotsForDay(any(), eq(date))).thenReturn(slotsResult)
    }

    @Test
    fun `finds matching entry with compatible service and available slot`() {
        val entry = testEntry()
        val zone = ZoneId.of("Europe/Moscow")
        val slot = SlotDto(
            date.atTime(10, 0).atZone(zone).toInstant(),
            date.atTime(11, 0).atZone(zone).toInstant(),
        )
        setupCommonMocks(listOf(entry), listOf(slot))

        val result = matchingService.findMatchingEntries(masterId, date)
        assertEquals(1, result.size)
        assertEquals(entry.id, result[0].id)
    }

    @Test
    fun `skips entry when no slot fits requested time window`() {
        val entry = testEntry(timeFrom = LocalTime.of(16, 0), timeTo = LocalTime.of(18, 0))
        val zone = ZoneId.of("Europe/Moscow")
        val slot = SlotDto(
            date.atTime(10, 0).atZone(zone).toInstant(),
            date.atTime(11, 0).atZone(zone).toInstant(),
        )
        setupCommonMocks(listOf(entry), listOf(slot))

        val result = matchingService.findMatchingEntries(masterId, date)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `returns FIFO order — oldest createdAt first`() {
        val entry1 = testEntry(createdAt = Instant.parse("2026-03-20T08:00:00Z"))
        val entry2 = testEntry(createdAt = Instant.parse("2026-03-20T12:00:00Z"))
        val zone = ZoneId.of("Europe/Moscow")
        val slot = SlotDto(
            date.atTime(10, 0).atZone(zone).toInstant(),
            date.atTime(11, 0).atZone(zone).toInstant(),
        )
        setupCommonMocks(listOf(entry1, entry2), listOf(slot))

        val result = matchingService.findMatchingEntries(masterId, date)
        assertEquals(2, result.size)
        assertEquals(entry1.id, result[0].id)
        assertEquals(entry2.id, result[1].id)
    }

    @Test
    fun `no match when service has no slots`() {
        val entry = testEntry()
        setupCommonMocks(listOf(entry), emptyList())

        val result = matchingService.findMatchingEntries(masterId, date)
        assertTrue(result.isEmpty())
    }
}
