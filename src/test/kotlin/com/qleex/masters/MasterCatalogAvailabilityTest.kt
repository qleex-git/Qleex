package com.qleex.masters

import com.qleex.bookings.BatchSlotAvailabilityService
import com.qleex.bookings.NextSlotService
import com.qleex.bookings.SlotEngine
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.intake.repository.IntakeFormRepository
import com.qleex.location.LandmarkService
import com.qleex.masters.dto.MasterCatalogFilters
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.enums.MasterSort
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.enums.TimeOfDay
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleExceptionRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterSearchProjection
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.MasterSlugHistoryRepository
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.masters.repository.ServiceVariantRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.EnumSet
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MasterCatalogAvailabilityTest {

    private val masterProfileRepository: MasterProfileRepository = mock()
    private val masterServiceRepository: MasterServiceRepository = mock()
    private val masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository = mock()
    private val serviceVariantRepository: ServiceVariantRepository = mock()
    private val nextSlotService: NextSlotService = mock()
    private val intakeFormRepository: IntakeFormRepository = mock()
    private val slugHistoryRepository: MasterSlugHistoryRepository = mock()
    private val masterProfileService: MasterProfileService = mock()
    private val landmarkService: LandmarkService = mock()
    private val scheduleRepository: MasterScheduleRepository = mock()
    private val exceptionRepository: MasterScheduleExceptionRepository = mock()
    private val timeBlockRepository: MasterTimeBlockRepository = mock()
    private val bookingRepository: BookingRepository = mock()

    // Monday 2026-03-16T08:00:00Z
    private val fixedClock = Clock.fixed(Instant.parse("2026-03-16T08:00:00Z"), ZoneOffset.UTC)
    private val slotEngine = SlotEngine(fixedClock)
    private val date = LocalDate.of(2026, 3, 16) // Monday

    private val masterId1 = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val masterId2 = UUID.fromString("00000000-0000-0000-0000-000000000011")
    private val user1 = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.MASTER)
    private val user2 = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
    private val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000003"), role = Role.CLIENT)

    private lateinit var service: MasterCatalogService

    private fun buildService(enabled: Boolean = true): MasterCatalogService {
        val batch = BatchSlotAvailabilityService(
            scheduleRepository, exceptionRepository, timeBlockRepository, bookingRepository, slotEngine,
            mock<com.qleex.masters.RecurringBreakExpander>(), fixedClock,
        )
        val flag = MasterAvailabilityFeatureFlag(MasterAvailabilityProperties(enabled = enabled))
        return MasterCatalogService(
            masterProfileRepository, masterServiceRepository, masterPortfolioPhotoRepository, serviceVariantRepository,
            nextSlotService, intakeFormRepository, slugHistoryRepository,
            masterProfileService, landmarkService, batch, slotEngine, flag,
            SimpleMeterRegistry(), MasterCatalogProperties(), fixedClock,
        )
    }

    @BeforeEach
    fun setUp() {
        service = buildService(enabled = true)
        // Default empty for the secondary loads used by buildSummaries / batch.
        whenever(serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(any())).thenReturn(emptyList())
        whenever(intakeFormRepository.findAllByServiceIdInAndIsActiveTrue(any())).thenReturn(emptyList())
        whenever(exceptionRepository.findAllByMasterIdInAndExceptionDateBetween(any(), any(), any())).thenReturn(emptyList())
        whenever(timeBlockRepository.findOverlappingRange(any<List<UUID>>(), any(), any())).thenReturn(emptyList())
        whenever(nextSlotService.findNextSlotBatch(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(emptyMap())
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun profile(id: UUID, user: com.qleex.users.entity.User): MasterProfile {
        val p = MasterProfile(user = user, displayName = "M${id.toString().takeLast(2)}", city = "Moscow", timezone = "UTC", bufferMinutes = 0)
        setId(p, id)
        return p
    }

    private fun svc(id: UUID, master: MasterProfile, duration: Int = 60): MasterService {
        val s = MasterService(master = master, name = "S${id.toString().takeLast(2)}", priceKopecks = 200000L, durationMinutes = duration, category = ServiceCategory.HAIRCUTS)
        setId(s, id)
        return s
    }

    private fun schedule(master: MasterProfile, start: LocalTime = LocalTime.of(9, 0), end: LocalTime = LocalTime.of(18, 0)): MasterSchedule {
        val s = MasterSchedule(master = master, dayOfWeek = DayOfWeek.MONDAY, startTime = start, endTime = end)
        setId(s, UUID.randomUUID())
        return s
    }

    private fun booking(master: MasterProfile, from: String, to: String): Booking {
        // `service` is required but only startsAt/endsAt are read by the slot engine.
        val b = Booking(
            client = clientUser, master = master, service = svc(UUID.randomUUID(), master),
            startsAt = Instant.parse(from), endsAt = Instant.parse(to),
            servicePriceSnapshotKopecks = 200000L,
        )
        setId(b, UUID.randomUUID())
        return b
    }

    /** Concrete projection double — trivial stubbing vs a 25-getter Mockito mock. */
    private fun projectionOf(id: UUID): MasterSearchProjection = object : MasterSearchProjection {
        override fun getId() = id
        override fun getDisplayName() = "M${id.toString().takeLast(2)}"
        override fun getAvatarUrl(): String? = null
        override fun getBio(): String? = null
        override fun getCity() = "Moscow"
        override fun getIsFeatured() = false
        override fun getSalonId(): UUID? = null
        override fun getSalonName(): String? = null
        override fun getAvgRating() = 4.5
        override fun getReviewCount() = 10L
        override fun getBookingCount() = 0L
        override fun getSlug(): String? = "m-${id.toString().takeLast(2)}"
        override fun getVacationStart(): LocalDate? = null
        override fun getVacationEnd(): LocalDate? = null
        override fun getFavoritesCount() = 0
        override fun getTimezone() = "UTC"
        override fun getBufferMinutes() = 0
        override fun getSlotStepMinutes() = 15
        override fun getSlotType() = "FIXED"
        override fun getLatitude(): Double? = null
        override fun getLongitude(): Double? = null
        override fun getDistanceMeters(): Double? = null
        override fun getAvgResponseMinutes(): Double? = null
        override fun getChatResponseAvgMinutes(): Double? = null
        override fun getChatResponseCount(): Int? = null
        override fun getLastActiveAt(): Instant? = null
        override fun getCreatedAt(): Instant = Instant.parse("2026-01-01T00:00:00Z")
        override fun getProfileType() = "INDIVIDUAL"
        override fun getWorkingSince(): Int? = null
        override fun getBookings30dCount(): Int = 0
        override fun getInnVerified(): Boolean = false
        override fun getPrecisionLevel(): String? = "EXACT"
        override fun getShortAddress(): String? = null
        override fun getUserId(): UUID = UUID.randomUUID()
        override fun getLandmark(): String? = null
        override fun getMatchTier(): Int = 0
    }

    private fun stubSearch(vararg projections: MasterSearchProjection) {
        whenever(
            masterProfileRepository.searchMasters(
                anyOrNull(), anyOrNull(), anyOrNull(), any(), anyOrNull(),
                anyOrNull(), anyOrNull(), anyOrNull(), any(), anyOrNull(),
                anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
                anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
                any(), any(),
                any(), anyOrNull(), any(),
                anyOrNull(), anyOrNull(),),
        ).thenReturn(projections.toList())
    }

    private fun filters(
        sort: MasterSort = MasterSort.DEFAULT,
        timesOfDay: EnumSet<TimeOfDay> = EnumSet.noneOf(TimeOfDay::class.java),
    ) = MasterCatalogFilters(sort = sort, availableDate = date, timesOfDay = timesOfDay)

    @Test
    fun `excludes a master whose only slots are fully booked`() {
        val p1 = profile(masterId1, user1)
        val p2 = profile(masterId2, user2)
        stubSearch(projectionOf(masterId1), projectionOf(masterId2))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(any()))
            .thenReturn(listOf(svc(UUID.randomUUID(), p1), svc(UUID.randomUUID(), p2)))
        whenever(scheduleRepository.findAllByMasterIdIn(any()))
            .thenReturn(listOf(schedule(p1), schedule(p2)))
        // master2 booked the entire working day → no free slot.
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any()))
            .thenReturn(listOf(booking(p2, "2026-03-16T09:00:00Z", "2026-03-16T18:00:00Z")))

        val result = service.listMastersByAvailability(filters(), page = 0, size = 20)

        assertFalse(result.degraded)
        assertEquals(1, result.total)
        assertEquals(masterId1, result.items.single().id)
        assertNotNull(result.items.single().earliestSlotAt)
        assertTrue(result.items.single().availableSlotsPreview.isNotEmpty())
    }

    @Test
    fun `time-of-day window filters out masters with no slot in window`() {
        val p1 = profile(masterId1, user1) // 09:00-18:00 → has morning + evening
        stubSearch(projectionOf(masterId1))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(any()))
            .thenReturn(listOf(svc(UUID.randomUUID(), p1)))
        // Works only 09:00-11:00 → morning only, nothing in the evening.
        whenever(scheduleRepository.findAllByMasterIdIn(any()))
            .thenReturn(listOf(schedule(p1, LocalTime.of(9, 0), LocalTime.of(11, 0))))

        val morning = service.listMastersByAvailability(filters(timesOfDay = EnumSet.of(TimeOfDay.MORNING)), 0, 20)
        assertEquals(1, morning.total)
        // Every previewed slot must start in the morning window.
        assertTrue(
            morning.items.single().availableSlotsPreview.all {
                it.atZone(ZoneOffset.UTC).toLocalTime() < LocalTime.of(12, 0)
            },
        )

        val evening = service.listMastersByAvailability(filters(timesOfDay = EnumSet.of(TimeOfDay.EVENING)), 0, 20)
        assertEquals(0, evening.total)
        assertTrue(evening.items.isEmpty())
    }

    @Test
    fun `suggestedNextDate is derived from candidates even when zero survive the window`() {
        val p1 = profile(masterId1, user1)
        stubSearch(projectionOf(masterId1))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(any()))
            .thenReturn(listOf(svc(UUID.randomUUID(), p1)))
        // Morning-only schedule, but the user asked for the evening → 0 survivors.
        whenever(scheduleRepository.findAllByMasterIdIn(any()))
            .thenReturn(listOf(schedule(p1, LocalTime.of(9, 0), LocalTime.of(11, 0))))
        // Candidate's next free slot is two days out.
        whenever(nextSlotService.findNextSlotBatch(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(mapOf(masterId1 to Instant.parse("2026-03-18T10:00:00Z")))

        val result = service.listMastersByAvailability(filters(timesOfDay = EnumSet.of(TimeOfDay.EVENING)), 0, 20)

        assertEquals(0, result.total)
        assertEquals(LocalDate.of(2026, 3, 18), result.suggestedNextDate)
    }

    @Test
    fun `suggestedNextDate is null when the next free slot is not after the requested date`() {
        val p1 = profile(masterId1, user1)
        stubSearch(projectionOf(masterId1))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(any()))
            .thenReturn(listOf(svc(UUID.randomUUID(), p1)))
        // Monday-only schedule → no slots on the requested Friday.
        whenever(scheduleRepository.findAllByMasterIdIn(any()))
            .thenReturn(listOf(schedule(p1)))
        // Next slot (2026-03-18) is BEFORE the requested date (2026-03-20) → not a
        // forward suggestion, so the escape hatch must stay empty.
        whenever(nextSlotService.findNextSlotBatch(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(mapOf(masterId1 to Instant.parse("2026-03-18T10:00:00Z")))

        val friday = LocalDate.of(2026, 3, 20)
        val result = service.listMastersByAvailability(
            MasterCatalogFilters(sort = MasterSort.DEFAULT, availableDate = friday),
            page = 0, size = 20,
        )

        assertEquals(0, result.total)
        assertEquals(null, result.suggestedNextDate)
    }

    @Test
    fun `flag off returns the plain catalog wrapped as one page (no slot data)`() {
        service = buildService(enabled = false)
        val p1 = profile(masterId1, user1)
        stubSearch(projectionOf(masterId1))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(any()))
            .thenReturn(listOf(svc(UUID.randomUUID(), p1)))

        val result = service.listMastersByAvailability(filters(), 0, 20)

        assertFalse(result.degraded)
        assertEquals(1, result.items.size)
        assertTrue(result.items.single().availableSlotsPreview.isEmpty())
        assertEquals(null, result.items.single().earliestSlotAt)
    }
}
