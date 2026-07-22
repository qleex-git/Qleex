package com.qleex.masters

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.CreateTimeBlockDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterTimeBlock
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class TimeBlockServiceTest {

    @Mock lateinit var timeBlockRepository: MasterTimeBlockRepository

    @Mock lateinit var masterProfileService: MasterProfileService

    @Mock lateinit var bookingRepository: BookingRepository

    private val fixedInstant = Instant.parse("2026-03-22T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private lateinit var service: TimeBlockService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val blockId = UUID.fromString("00000000-0000-0000-0000-000000000099")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(timezone: String = "UTC"): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = timezone)
        setId(profile, masterId)
        return profile
    }

    @BeforeEach
    fun setUp() {
        service = TimeBlockService(timeBlockRepository, masterProfileService, bookingRepository, fixedClock)
    }

    // --- create ---

    @Test
    fun `create_success`() {
        val profile = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any()))
            .thenReturn(emptyList())
        whenever(timeBlockRepository.countFutureByMasterId(eq(masterId), any())).thenReturn(0L)
        whenever(timeBlockRepository.save(any<MasterTimeBlock>())).thenAnswer {
            val block = it.arguments[0] as MasterTimeBlock
            setId(block, blockId)
            block
        }

        val dto = CreateTimeBlockDto(
            startsAt = Instant.parse("2026-03-22T10:00:00Z"),
            endsAt = Instant.parse("2026-03-22T12:00:00Z"),
            reason = "Lunch break",
        )
        val result = service.create(masterUser, dto)

        assertEquals(blockId, result.id)
        assertEquals(dto.startsAt, result.startsAt)
        assertEquals(dto.endsAt, result.endsAt)
        assertEquals("Lunch break", result.reason)
    }

    @Test
    fun `create_rejectsPastStartTime`() {
        val profile = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)

        val dto = CreateTimeBlockDto(
            startsAt = Instant.parse("2026-03-22T07:00:00Z"), // before fixedInstant
            endsAt = Instant.parse("2026-03-22T09:00:00Z"),
        )
        val ex = assertThrows(BusinessRuleException::class.java) { service.create(masterUser, dto) }
        assertTrue(ex.message!!.contains("будущем"))
    }

    @Test
    fun `create_rejectsEndBeforeStart`() {
        val profile = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)

        val dto = CreateTimeBlockDto(
            startsAt = Instant.parse("2026-03-22T12:00:00Z"),
            endsAt = Instant.parse("2026-03-22T10:00:00Z"),
        )
        val ex = assertThrows(BusinessRuleException::class.java) { service.create(masterUser, dto) }
        assertTrue(ex.message!!.contains("после начала"))
    }

    @Test
    fun `create_rejectsOver30Days`() {
        val profile = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)

        val dto = CreateTimeBlockDto(
            startsAt = Instant.parse("2026-03-22T10:00:00Z"),
            endsAt = Instant.parse("2026-04-22T11:00:00Z"), // > 30 days
        )
        val ex = assertThrows(BusinessRuleException::class.java) { service.create(masterUser, dto) }
        assertTrue(ex.message!!.contains("30 дней"))
    }

    @Test
    fun `create_allowsMultiDayBlock`() {
        // T1.5 — the single-day v1 restriction is lifted; a multi-day block (e.g. a vacation) is allowed.
        val profile = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any())).thenReturn(emptyList())
        whenever(timeBlockRepository.countFutureByMasterId(eq(masterId), any())).thenReturn(0L)
        whenever(timeBlockRepository.save(any<MasterTimeBlock>())).thenAnswer {
            val block = it.arguments[0] as MasterTimeBlock
            setId(block, blockId)
            block
        }

        val dto = CreateTimeBlockDto(
            startsAt = Instant.parse("2026-03-22T10:00:00Z"),
            endsAt = Instant.parse("2026-03-25T10:00:00Z"), // 3 days
        )
        val result = service.create(masterUser, dto)
        assertEquals(blockId, result.id)
    }

    @Test
    fun `create_rejectsOverlapWithBooking`() {
        val profile = testMasterProfile()
        val masterService = com.qleex.masters.entity.MasterService(
            master = profile, name = "Haircut", priceKopecks = 200000, durationMinutes = 60,
        )
        setId(masterService, UUID.randomUUID())
        val booking = Booking(
            client = testUser(id = UUID.randomUUID(), role = Role.CLIENT),
            master = profile,
            service = masterService,
            startsAt = Instant.parse("2026-03-22T10:00:00Z"),
            endsAt = Instant.parse("2026-03-22T11:00:00Z"),
            status = BookingStatus.CONFIRMED,
            servicePriceSnapshotKopecks = 200000,
            depositPercentSnapshot = 20,
        )

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any()))
            .thenReturn(listOf(booking))

        val dto = CreateTimeBlockDto(
            startsAt = Instant.parse("2026-03-22T10:30:00Z"),
            endsAt = Instant.parse("2026-03-22T12:00:00Z"),
        )
        val ex = assertThrows(BusinessRuleException::class.java) { service.create(masterUser, dto) }
        assertTrue(ex.message!!.contains("пересекается"))
    }

    @Test
    fun `create_maxFutureBlocksLimit`() {
        val profile = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any()))
            .thenReturn(emptyList())
        whenever(timeBlockRepository.countFutureByMasterId(eq(masterId), any())).thenReturn(50L)

        val dto = CreateTimeBlockDto(
            startsAt = Instant.parse("2026-03-22T10:00:00Z"),
            endsAt = Instant.parse("2026-03-22T12:00:00Z"),
        )
        val ex = assertThrows(BusinessRuleException::class.java) { service.create(masterUser, dto) }
        assertTrue(ex.message!!.contains("лимит"))
    }

    @Test
    fun `create_reasonTrimsBlankToNull`() {
        val profile = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any()))
            .thenReturn(emptyList())
        whenever(timeBlockRepository.countFutureByMasterId(eq(masterId), any())).thenReturn(0L)
        whenever(timeBlockRepository.save(any<MasterTimeBlock>())).thenAnswer {
            val block = it.arguments[0] as MasterTimeBlock
            setId(block, blockId)
            block
        }

        val dto = CreateTimeBlockDto(
            startsAt = Instant.parse("2026-03-22T10:00:00Z"),
            endsAt = Instant.parse("2026-03-22T12:00:00Z"),
            reason = "  ",
        )
        val result = service.create(masterUser, dto)
        assertNull(result.reason)

        // Verify saved entity has null reason
        val captor = argumentCaptor<MasterTimeBlock>()
        verify(timeBlockRepository).save(captor.capture())
        assertNull(captor.firstValue.reason)
    }

    // --- delete ---

    @Test
    fun `delete_success`() {
        val profile = testMasterProfile()
        val block = MasterTimeBlock(
            master = profile,
            startsAt = Instant.parse("2026-03-22T10:00:00Z"),
            endsAt = Instant.parse("2026-03-22T12:00:00Z"),
        )
        setId(block, blockId)

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(timeBlockRepository.findByIdAndMasterId(blockId, masterId)).thenReturn(block)

        service.delete(masterUser, blockId)

        verify(timeBlockRepository).delete(block)
    }

    @Test
    fun `delete_rejectsPastBlock`() {
        val profile = testMasterProfile()
        val block = MasterTimeBlock(
            master = profile,
            startsAt = Instant.parse("2026-03-22T07:00:00Z"), // before fixedInstant
            endsAt = Instant.parse("2026-03-22T08:00:00Z"),
        )
        setId(block, blockId)

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(timeBlockRepository.findByIdAndMasterId(blockId, masterId)).thenReturn(block)

        val ex = assertThrows(BusinessRuleException::class.java) { service.delete(masterUser, blockId) }
        assertTrue(ex.message!!.contains("прошедшую"))
    }

    @Test
    fun `delete_notFound`() {
        val profile = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(timeBlockRepository.findByIdAndMasterId(any(), eq(masterId))).thenReturn(null)

        assertThrows(NotFoundException::class.java) { service.delete(masterUser, blockId) }
    }

    // --- list ---

    @Test
    fun `list_returnsOverlappingRange`() {
        val profile = testMasterProfile()
        val block = MasterTimeBlock(
            master = profile,
            startsAt = Instant.parse("2026-03-22T10:00:00Z"),
            endsAt = Instant.parse("2026-03-22T12:00:00Z"),
            reason = "Break",
        )
        setId(block, blockId)

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(timeBlockRepository.findOverlappingRange(eq(masterId), any(), any()))
            .thenReturn(listOf(block))

        val from = Instant.parse("2026-03-22T00:00:00Z")
        val to = Instant.parse("2026-03-23T00:00:00Z")
        val result = service.list(masterUser, from, to)

        assertEquals(1, result.size)
        assertEquals(blockId, result[0].id)
        assertEquals("Break", result[0].reason)
    }

    @Test
    fun `list_rejectsRangeOver90Days`() {
        val profile = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)

        val from = Instant.parse("2026-03-22T00:00:00Z")
        val to = Instant.parse("2026-07-01T00:00:00Z") // > 90 days

        val ex = assertThrows(BusinessRuleException::class.java) { service.list(masterUser, from, to) }
        assertTrue(ex.message!!.contains("90"))
    }
}
