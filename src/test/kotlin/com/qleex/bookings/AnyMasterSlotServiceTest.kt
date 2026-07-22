package com.qleex.bookings

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.masters.entity.*
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.repository.*
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.*
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AnyMasterSlotServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository

    @Mock lateinit var masterScheduleExceptionRepository: MasterScheduleExceptionRepository

    @Mock lateinit var timeBlockRepository: MasterTimeBlockRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var serviceVariantRepository: ServiceVariantRepository

    @Mock lateinit var reviewRepository: ReviewRepository

    @Mock private lateinit var recurringBreakExpander: com.qleex.masters.RecurringBreakExpander

    // Monday 2026-03-16T08:00:00Z
    private val fixedClock = Clock.fixed(Instant.parse("2026-03-16T08:00:00Z"), ZoneOffset.UTC)
    private val slotEngine = SlotEngine(fixedClock)
    private lateinit var service: AnyMasterSlotService

    private val masterId1 = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val masterId2 = UUID.fromString("00000000-0000-0000-0000-000000000011")
    private val serviceId1 = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val serviceId2 = UUID.fromString("00000000-0000-0000-0000-000000000021")
    private val masterUser1 = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.MASTER)
    private val masterUser2 = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
    private val clientUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000003"), role = Role.CLIENT)

    private val testDate = LocalDate.of(2026, 3, 16) // Monday

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testProfile(
        id: UUID,
        user: com.qleex.users.entity.User,
        city: String = "Moscow",
        timezone: String = "UTC",
        bufferMinutes: Int = 0,
        vacationStart: LocalDate? = null,
        vacationEnd: LocalDate? = null,
        taxStatus: com.qleex.masters.enums.TaxStatus = com.qleex.masters.enums.TaxStatus.NOT_SET,
    ): MasterProfile {
        val p = MasterProfile(
            user = user,
            displayName = "Master ${id.toString().takeLast(2)}",
            city = city,
            timezone = timezone,
            bufferMinutes = bufferMinutes,
        )
        p.vacationStart = vacationStart
        p.vacationEnd = vacationEnd
        p.taxStatus = taxStatus
        setId(p, id)
        return p
    }

    private fun testMasterService(
        id: UUID,
        master: MasterProfile,
        category: ServiceCategory = ServiceCategory.HAIRCUTS,
        durationMinutes: Int = 60,
        priceKopecks: Long = 200000L,
    ): MasterService {
        val s = MasterService(
            master = master,
            name = "Service ${id.toString().takeLast(2)}",
            priceKopecks = priceKopecks,
            durationMinutes = durationMinutes,
            category = category,
        )
        setId(s, id)
        return s
    }

    private fun schedule(master: MasterProfile, dow: DayOfWeek): MasterSchedule {
        val s = MasterSchedule(
            master = master,
            dayOfWeek = dow,
            startTime = LocalTime.of(9, 0),
            endTime = LocalTime.of(18, 0),
        )
        setId(s, UUID.randomUUID())
        return s
    }

    @BeforeEach
    fun setUp() {
        // The batch slot mechanics were extracted into BatchSlotAvailabilityService.
        // Wiring a REAL one over the same mocked repos keeps this test a faithful
        // before/after snapshot guard for the /any-master output.
        val batchService = BatchSlotAvailabilityService(
            masterScheduleRepository, masterScheduleExceptionRepository,
            timeBlockRepository, bookingRepository,
            slotEngine, recurringBreakExpander, fixedClock,
        )
        service = AnyMasterSlotService(
            masterProfileRepository, masterServiceRepository,
            serviceVariantRepository, reviewRepository,
            slotEngine, batchService,
        )
    }

    private fun setupDefaults(
        masters: List<MasterProfile>,
        services: List<MasterService>,
        schedules: List<MasterSchedule>,
        bookings: List<Booking> = emptyList(),
        timeBlocks: List<MasterTimeBlock> = emptyList(),
        variants: List<ServiceVariant> = emptyList(),
        ratings: Map<UUID, Double?> = emptyMap(),
    ) {
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(org.springframework.data.domain.PageImpl(masters))
        whenever(masterProfileRepository.findAllByIsActiveTrueAndCityIgnoreCase(any())).thenAnswer { inv ->
            val city = inv.getArgument<String>(0)
            masters.filter { it.city.equals(city, ignoreCase = true) }
        }
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(any())).thenReturn(services)
        whenever(masterScheduleRepository.findAllByMasterIdIn(any())).thenReturn(schedules)
        whenever(masterScheduleExceptionRepository.findAllByMasterIdInAndExceptionDateBetween(any(), any(), any()))
            .thenReturn(emptyList())
        whenever(bookingRepository.findPersonalNonCancelledForMastersInRange(any(), any(), any())).thenReturn(bookings)
        whenever(timeBlockRepository.findOverlappingRange(any<List<UUID>>(), any(), any())).thenReturn(timeBlocks)
        whenever(serviceVariantRepository.findAllByServiceIdInAndIsActiveTrue(any())).thenReturn(variants)

        for (master in masters) {
            whenever(reviewRepository.averageRatingByMasterId(master.id!!))
                .thenReturn(ratings[master.id])
        }
    }

    @Test
    fun `slotsFromMultipleMasters — two masters with matching category produce slots from both`() {
        val profile1 = testProfile(masterId1, masterUser1)
        val profile2 = testProfile(masterId2, masterUser2)
        val svc1 = testMasterService(serviceId1, profile1, ServiceCategory.HAIRCUTS)
        val svc2 = testMasterService(serviceId2, profile2, ServiceCategory.HAIRCUTS)
        val sched1 = schedule(profile1, DayOfWeek.MONDAY)
        val sched2 = schedule(profile2, DayOfWeek.MONDAY)

        setupDefaults(
            masters = listOf(profile1, profile2),
            services = listOf(svc1, svc2),
            schedules = listOf(sched1, sched2),
        )

        val result = service.findSlots(ServiceCategory.HAIRCUTS, testDate, null)

        assertTrue(result.isNotEmpty())
        val masterIdsInResult = result.map { it.masterId }.toSet()
        assertEquals(setOf(masterId1, masterId2), masterIdsInResult)
    }

    @Test
    fun `tax-visibility gate — when enforced, NOT_SET masters are excluded from any-master slots`() {
        val declared = testProfile(masterId1, masterUser1, taxStatus = com.qleex.masters.enums.TaxStatus.NPD)
        val undeclared = testProfile(masterId2, masterUser2, taxStatus = com.qleex.masters.enums.TaxStatus.NOT_SET)
        setupDefaults(
            masters = listOf(declared, undeclared),
            services = listOf(
                testMasterService(serviceId1, declared, ServiceCategory.HAIRCUTS),
                testMasterService(serviceId2, undeclared, ServiceCategory.HAIRCUTS),
            ),
            schedules = listOf(schedule(declared, DayOfWeek.MONDAY), schedule(undeclared, DayOfWeek.MONDAY)),
        )
        val gated = AnyMasterSlotService(
            masterProfileRepository, masterServiceRepository, serviceVariantRepository, reviewRepository,
            slotEngine,
            BatchSlotAvailabilityService(
                masterScheduleRepository, masterScheduleExceptionRepository,
                timeBlockRepository, bookingRepository, slotEngine, recurringBreakExpander, fixedClock,
            ),
            com.qleex.masters.MasterCatalogProperties(requireTaxDeclaration = true),
        )

        val result = gated.findSlots(ServiceCategory.HAIRCUTS, testDate, null)

        assertEquals(setOf(masterId1), result.map { it.masterId }.toSet())
    }

    @Test
    fun `moderation gate — non-APPROVED masters (PENDING REJECTED BLOCKED) excluded from any-master slots`() {
        val approved = testProfile(masterId1, masterUser1)
            .apply { moderationStatus = com.qleex.masters.enums.MasterModerationStatus.APPROVED }
        val pending = testProfile(masterId2, masterUser2)
            .apply { moderationStatus = com.qleex.masters.enums.MasterModerationStatus.PENDING }
        val rejUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000004"), role = Role.MASTER)
        val blkUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000005"), role = Role.MASTER)
        val rejId = UUID.fromString("00000000-0000-0000-0000-000000000012")
        val blkId = UUID.fromString("00000000-0000-0000-0000-000000000013")
        val rejected = testProfile(rejId, rejUser)
            .apply { moderationStatus = com.qleex.masters.enums.MasterModerationStatus.REJECTED }
        val blocked = testProfile(blkId, blkUser)
            .apply { moderationStatus = com.qleex.masters.enums.MasterModerationStatus.BLOCKED }

        setupDefaults(
            masters = listOf(approved, pending, rejected, blocked),
            services = listOf(
                testMasterService(serviceId1, approved, ServiceCategory.HAIRCUTS),
                testMasterService(serviceId2, pending, ServiceCategory.HAIRCUTS),
                testMasterService(UUID.fromString("00000000-0000-0000-0000-000000000022"), rejected, ServiceCategory.HAIRCUTS),
                testMasterService(UUID.fromString("00000000-0000-0000-0000-000000000023"), blocked, ServiceCategory.HAIRCUTS),
            ),
            schedules = listOf(
                schedule(approved, DayOfWeek.MONDAY),
                schedule(pending, DayOfWeek.MONDAY),
                schedule(rejected, DayOfWeek.MONDAY),
                schedule(blocked, DayOfWeek.MONDAY),
            ),
        )

        val result = service.findSlots(ServiceCategory.HAIRCUTS, testDate, null)

        // Only the APPROVED master's slots surface.
        assertTrue(result.isNotEmpty())
        assertEquals(setOf(masterId1), result.map { it.masterId }.toSet())
    }

    @Test
    fun `filtersByCategory — only services matching requested category included`() {
        val profile1 = testProfile(masterId1, masterUser1)
        val hairService = testMasterService(serviceId1, profile1, ServiceCategory.HAIRCUTS)
        val nailsService = testMasterService(serviceId2, profile1, ServiceCategory.MANICURE)
        val sched = schedule(profile1, DayOfWeek.MONDAY)

        setupDefaults(
            masters = listOf(profile1),
            services = listOf(hairService, nailsService),
            schedules = listOf(sched),
        )

        val result = service.findSlots(ServiceCategory.MANICURE, testDate, null)

        assertTrue(result.isNotEmpty())
        assertTrue(result.all { it.serviceId == serviceId2 })
        assertTrue(result.all { it.serviceTitle == "Service 21" })
    }

    @Test
    fun `filtersByCity — only masters in requested city included`() {
        val profileMoscow = testProfile(masterId1, masterUser1, city = "Moscow")
        val profileSpb = testProfile(masterId2, masterUser2, city = "Saint Petersburg")
        val svc1 = testMasterService(serviceId1, profileMoscow, ServiceCategory.HAIRCUTS)
        val svc2 = testMasterService(serviceId2, profileSpb, ServiceCategory.HAIRCUTS)
        val sched1 = schedule(profileMoscow, DayOfWeek.MONDAY)
        val sched2 = schedule(profileSpb, DayOfWeek.MONDAY)

        setupDefaults(
            masters = listOf(profileMoscow, profileSpb),
            services = listOf(svc1, svc2),
            schedules = listOf(sched1, sched2),
        )

        val result = service.findSlots(ServiceCategory.HAIRCUTS, testDate, "Moscow")

        assertTrue(result.isNotEmpty())
        assertTrue(result.all { it.masterId == masterId1 })
    }

    @Test
    fun `respectsVacation — master on vacation returns no slots for that master`() {
        val profile1 = testProfile(
            masterId1, masterUser1,
            vacationStart = LocalDate.of(2026, 3, 15),
            vacationEnd = LocalDate.of(2026, 3, 20),
        )
        val profile2 = testProfile(masterId2, masterUser2)
        val svc1 = testMasterService(serviceId1, profile1, ServiceCategory.HAIRCUTS)
        val svc2 = testMasterService(serviceId2, profile2, ServiceCategory.HAIRCUTS)
        val sched1 = schedule(profile1, DayOfWeek.MONDAY)
        val sched2 = schedule(profile2, DayOfWeek.MONDAY)

        setupDefaults(
            masters = listOf(profile1, profile2),
            services = listOf(svc1, svc2),
            schedules = listOf(sched1, sched2),
        )

        val result = service.findSlots(ServiceCategory.HAIRCUTS, testDate, null)

        // Only master2 should have slots
        assertTrue(result.isNotEmpty())
        assertTrue(result.all { it.masterId == masterId2 })
    }

    @Test
    fun `respectsTimeBlocks — blocked time excluded`() {
        val profile1 = testProfile(masterId1, masterUser1)
        val svc1 = testMasterService(serviceId1, profile1, ServiceCategory.HAIRCUTS, durationMinutes = 60)
        val sched1 = schedule(profile1, DayOfWeek.MONDAY)

        // Block 09:00-12:00
        val block = MasterTimeBlock(
            master = profile1,
            startsAt = Instant.parse("2026-03-16T09:00:00Z"),
            endsAt = Instant.parse("2026-03-16T12:00:00Z"),
            reason = "Personal",
        )
        setId(block, UUID.randomUUID())

        setupDefaults(
            masters = listOf(profile1),
            services = listOf(svc1),
            schedules = listOf(sched1),
            timeBlocks = listOf(block),
        )

        val result = service.findSlots(ServiceCategory.HAIRCUTS, testDate, null)

        assertTrue(result.isNotEmpty())
        // No slot should start before 12:00
        assertTrue(result.all { it.startsAt >= Instant.parse("2026-03-16T12:00:00Z") })
    }

    @Test
    fun `maxFiftyResults — many slots truncated to 50`() {
        // Create many masters with lots of slots to exceed 50
        val masters = mutableListOf<MasterProfile>()
        val services = mutableListOf<MasterService>()
        val schedules = mutableListOf<MasterSchedule>()

        for (i in 0 until 10) {
            val uid = UUID.fromString("00000000-0000-0000-0000-00000000010$i")
            val mid = UUID.fromString("00000000-0000-0000-0000-00000000020$i")
            val sid = UUID.fromString("00000000-0000-0000-0000-00000000030$i")
            val user = testUser(id = uid, role = Role.MASTER)
            val profile = testProfile(mid, user)
            val svc = testMasterService(sid, profile, ServiceCategory.HAIRCUTS, durationMinutes = 30) // many slots in 9-18
            val sched = schedule(profile, DayOfWeek.MONDAY)
            masters.add(profile)
            services.add(svc)
            schedules.add(sched)
        }

        setupDefaults(
            masters = masters,
            services = services,
            schedules = schedules,
        )

        val result = service.findSlots(ServiceCategory.HAIRCUTS, testDate, null)

        // 10 masters x ~18 slots each (30-min in 9h window with 15-min step) >> 50
        assertTrue(result.size <= 50)
        assertEquals(50, result.size)
    }

    @Test
    fun `deterministicRanking — startsAt ASC, rating DESC, price ASC`() {
        val profile1 = testProfile(masterId1, masterUser1)
        val profile2 = testProfile(masterId2, masterUser2)
        val svc1 = testMasterService(serviceId1, profile1, ServiceCategory.HAIRCUTS, priceKopecks = 300000)
        val svc2 = testMasterService(serviceId2, profile2, ServiceCategory.HAIRCUTS, priceKopecks = 200000)
        val sched1 = schedule(profile1, DayOfWeek.MONDAY)
        val sched2 = schedule(profile2, DayOfWeek.MONDAY)

        setupDefaults(
            masters = listOf(profile1, profile2),
            services = listOf(svc1, svc2),
            schedules = listOf(sched1, sched2),
            ratings = mapOf(masterId1 to 4.5, masterId2 to 4.8),
        )

        val result = service.findSlots(ServiceCategory.HAIRCUTS, testDate, null)

        assertTrue(result.size >= 2)

        // Verify startsAt is non-decreasing
        for (i in 1 until result.size) {
            assertTrue(result[i].startsAt >= result[i - 1].startsAt,
                "startsAt should be non-decreasing: ${result[i - 1].startsAt} <= ${result[i].startsAt}")
        }

        // For slots at the same time, higher rating should come first
        val sameTimeGroups = result.groupBy { it.startsAt }
        for ((_, slots) in sameTimeGroups) {
            if (slots.size >= 2) {
                val first = slots[0]
                val second = slots[1]
                assertTrue((first.masterRating ?: 0.0) >= (second.masterRating ?: 0.0),
                    "Higher rating should come first at same time: ${first.masterRating} >= ${second.masterRating}")
            }
        }
    }

    @Test
    fun `emptyWhenNoMasters — no matching masters returns empty list`() {
        setupDefaults(
            masters = emptyList(),
            services = emptyList(),
            schedules = emptyList(),
        )

        val result = service.findSlots(ServiceCategory.HAIRCUTS, testDate, null)

        assertTrue(result.isEmpty())
    }
}
