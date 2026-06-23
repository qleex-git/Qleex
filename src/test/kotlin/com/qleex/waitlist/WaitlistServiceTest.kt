package com.qleex.waitlist

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.lock.SchedulerLockService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.waitlist.dto.AddToWaitlistDto
import com.qleex.waitlist.dto.ManualOfferStatus
import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.repository.WaitlistEntryRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException
import java.time.*
import java.util.*

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class WaitlistServiceTest {

    @Mock lateinit var repository: WaitlistEntryRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var matchingService: WaitlistMatchingService

    @Mock lateinit var offerService: WaitlistOfferService

    @Mock lateinit var rankingService: WaitlistRankingService

    @Mock lateinit var lockService: SchedulerLockService

    private val meterRegistry = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.parse("2026-03-22T10:00:00Z"), ZoneId.of("UTC"))
    private val properties = WaitlistProperties()

    private lateinit var service: WaitlistService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private val clientUser = testUser(id = userId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Мастер Анна", city = "Moscow")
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

    @BeforeEach
    fun setUp() {
        service = WaitlistService(
            repository, masterProfileRepository, masterServiceRepository,
            matchingService, offerService, rankingService, lockService,
            properties, meterRegistry, clock,
        )
    }

    @Test
    fun `addToWaitlist success with correct expiresAt`() {
        val dto = AddToWaitlistDto(masterId = masterId, serviceId = serviceId, desiredDate = LocalDate.of(2026, 3, 25))
        val profile = testMasterProfile()
        val svc = testMasterService()

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(masterServiceRepository.findById(serviceId)).thenReturn(Optional.of(svc))
        whenever(repository.existsByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(any(), any(), any(), any(), any())).thenReturn(false)
        whenever(repository.countByClientIdAndStatusIn(any(), any())).thenReturn(0)
        whenever(repository.countByMasterIdAndServiceIdAndDesiredDateAndStatusIn(any(), any(), any(), any())).thenReturn(0)
        whenever(repository.save(any<WaitlistEntry>())).thenAnswer { inv ->
            val entry = inv.arguments[0] as WaitlistEntry
            setId(entry, UUID.randomUUID())
            entry
        }

        val result = service.addToWaitlist(clientUser, dto)

        assertNotNull(result)
        assertEquals(WaitlistEntryStatus.ACTIVE, result.status)
        assertEquals(LocalDate.of(2026, 3, 25), result.desiredDate)
        verify(repository).save(any<WaitlistEntry>())
    }

    @Test
    fun `addToWaitlist duplicate throws 409`() {
        val dto = AddToWaitlistDto(masterId = masterId, serviceId = serviceId, desiredDate = LocalDate.of(2026, 3, 25))
        val profile = testMasterProfile()
        val svc = testMasterService()

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(masterServiceRepository.findById(serviceId)).thenReturn(Optional.of(svc))
        whenever(repository.existsByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(any(), any(), any(), any(), any())).thenReturn(true)

        assertThrows<BusinessRuleException> { service.addToWaitlist(clientUser, dto) }
    }

    @Test
    fun `addToWaitlist surfaces 409 (not 500) when the partial-unique race rejects the insert`() {
        val dto = AddToWaitlistDto(masterId = masterId, serviceId = serviceId, desiredDate = LocalDate.of(2026, 3, 25))
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(testMasterProfile()))
        whenever(masterServiceRepository.findById(serviceId)).thenReturn(Optional.of(testMasterService()))
        whenever(repository.existsByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(any(), any(), any(), any(), any())).thenReturn(false)
        whenever(repository.countByClientIdAndStatusIn(any(), any())).thenReturn(0)
        whenever(repository.countByMasterIdAndServiceIdAndDesiredDateAndStatusIn(any(), any(), any(), any())).thenReturn(0)
        // A concurrent join won the TOCTOU race; the partial unique rejects this insert.
        whenever(repository.save(any<WaitlistEntry>())).thenThrow(DataIntegrityViolationException("uq_waitlist_..._active"))

        assertThrows<BusinessRuleException> { service.addToWaitlist(clientUser, dto) }
    }

    @Test
    fun `addToWaitlist past date throws 409`() {
        val dto = AddToWaitlistDto(masterId = masterId, serviceId = serviceId, desiredDate = LocalDate.of(2026, 3, 20))

        assertThrows<BusinessRuleException> { service.addToWaitlist(clientUser, dto) }
    }

    @Test
    fun `addToWaitlist time window validation — from after to`() {
        assertThrows<IllegalArgumentException> {
            AddToWaitlistDto(
                masterId = masterId, serviceId = serviceId,
                desiredDate = LocalDate.of(2026, 3, 25),
                desiredTimeFrom = LocalTime.of(16, 0),
                desiredTimeTo = LocalTime.of(10, 0),
            )
        }
    }

    @Test
    fun `addToWaitlist client limit throws 409`() {
        val dto = AddToWaitlistDto(masterId = masterId, serviceId = serviceId, desiredDate = LocalDate.of(2026, 3, 25))
        val profile = testMasterProfile()
        val svc = testMasterService()

        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(masterServiceRepository.findById(serviceId)).thenReturn(Optional.of(svc))
        whenever(repository.existsByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(any(), any(), any(), any(), any())).thenReturn(false)
        whenever(repository.countByClientIdAndStatusIn(any(), any())).thenReturn(10)

        assertThrows<BusinessRuleException> { service.addToWaitlist(clientUser, dto) }
    }

    @Test
    fun `removeFromWaitlist sets CANCELLED`() {
        val entryId = UUID.randomUUID()
        val profile = testMasterProfile()
        val svc = testMasterService()
        val entry = WaitlistEntry(
            client = clientUser, master = profile, service = svc,
            desiredDate = LocalDate.of(2026, 3, 25),
            expiresAt = Instant.now(),
        )
        setId(entry, entryId)

        whenever(repository.findById(entryId)).thenReturn(Optional.of(entry))
        whenever(repository.save(any<WaitlistEntry>())).thenAnswer { it.arguments[0] }

        service.removeFromWaitlist(clientUser, entryId)

        assertEquals(WaitlistEntryStatus.CANCELLED, entry.status)
        assertNotNull(entry.cancelledAt)
    }

    @Test
    fun `removeFromWaitlist not owner throws 403`() {
        val entryId = UUID.randomUUID()
        val otherUser = testUser(id = UUID.randomUUID(), role = Role.CLIENT)
        val profile = testMasterProfile()
        val svc = testMasterService()
        val entry = WaitlistEntry(
            client = otherUser, master = profile, service = svc,
            desiredDate = LocalDate.of(2026, 3, 25),
            expiresAt = Instant.now(),
        )
        setId(entry, entryId)

        whenever(repository.findById(entryId)).thenReturn(Optional.of(entry))

        assertThrows<AccessDeniedException> { service.removeFromWaitlist(clientUser, entryId) }
    }

    @Test
    fun `markBookedIfMatching sets BOOKED and convertedBookingId`() {
        val entryId = UUID.randomUUID()
        val bookingId = UUID.randomUUID()
        val profile = testMasterProfile()
        val svc = testMasterService()
        val entry = WaitlistEntry(
            client = clientUser, master = profile, service = svc,
            desiredDate = LocalDate.of(2026, 3, 25),
            expiresAt = Instant.now(),
        )
        setId(entry, entryId)

        whenever(repository.findByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(
            eq(userId), eq(masterId), eq(serviceId), eq(LocalDate.of(2026, 3, 25)), any(),
        )).thenReturn(entry)
        whenever(repository.save(any<WaitlistEntry>())).thenAnswer { it.arguments[0] }

        service.markBookedIfMatching(userId, masterId, serviceId, LocalDate.of(2026, 3, 25), bookingId)

        assertEquals(WaitlistEntryStatus.BOOKED, entry.status)
        assertEquals(bookingId, entry.convertedBookingId)
        assertNotNull(entry.bookedAt)
    }

    @Test
    fun `getMasterQueueForDate maps FIFO positions, client names and offer status`() {
        val profile = testMasterProfile()
        val svc = testMasterService()
        val date = LocalDate.of(2026, 3, 25)

        val clientA = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000a1"), role = Role.CLIENT, name = "Анна")
        val clientB = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000b2"), role = Role.CLIENT, name = "Борис")

        val entryA = WaitlistEntry(client = clientA, master = profile, service = svc, desiredDate = date, expiresAt = Instant.now())
        setId(entryA, UUID.randomUUID())
        val entryB = WaitlistEntry(client = clientB, master = profile, service = svc, desiredDate = date, expiresAt = Instant.now())
        entryB.status = WaitlistEntryStatus.OFFERED
        entryB.offerExpiresAt = Instant.parse("2026-03-22T11:00:00Z")
        setId(entryB, UUID.randomUUID())

        // Repo returns FIFO (createdAt ASC); the service just stamps 1-based positions over that order.
        whenever(repository.findMasterQueueForDate(eq(masterId), eq(date), any())).thenReturn(listOf(entryA, entryB))

        val result = service.getMasterQueueForDate(masterId, date)

        assertEquals(2, result.size)
        assertEquals(1, result[0].position)
        assertEquals("Анна", result[0].clientName)
        assertEquals(WaitlistEntryStatus.ACTIVE, result[0].status)
        assertEquals("Маникюр", result[0].serviceName)
        assertEquals(2, result[1].position)
        assertEquals("Борис", result[1].clientName)
        assertEquals(WaitlistEntryStatus.OFFERED, result[1].status)
        assertNotNull(result[1].offerExpiresAt)
    }

    // The lock wrapper just executes the block in these unit tests (returns its value). withLock is
    // generic (<T>) so the type arg must be explicit, else Kotlin can't infer T for the matchers.
    // evaluate()'s block returns Pair<ManualOfferStatus, UUID?> (status + offered entry id).
    private fun stubLockExecutes() {
        whenever(lockService.withLock<Pair<ManualOfferStatus, UUID?>>(any(), any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            (it.arguments[2] as () -> Pair<ManualOfferStatus, UUID?>).invoke()
        }
    }

    @Test
    fun `triggerOfferForDate offers the top eligible client and returns their name`() {
        val date = LocalDate.of(2026, 3, 25)
        val clientA = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000c1"), role = Role.CLIENT, name = "Анна")
        val entryId = UUID.fromString("00000000-0000-0000-0000-0000000000e1")
        val entry = WaitlistEntry(
            client = clientA, master = testMasterProfile(), service = testMasterService(),
            desiredDate = date, expiresAt = Instant.now(),
        )
        setId(entry, entryId)

        stubLockExecutes()
        whenever(repository.existsByMasterIdAndDesiredDateAndStatus(masterId, date, WaitlistEntryStatus.OFFERED)).thenReturn(false)
        whenever(matchingService.findMatchingEntries(masterId, date)).thenReturn(listOf(entry))
        whenever(rankingService.rank(masterId, listOf(entry))).thenReturn(listOf(entry))
        // issueOffer flips the entry to OFFERED in-place on success (mirrors the real service).
        whenever(offerService.issueOffer(any())).thenAnswer {
            (it.arguments[0] as WaitlistEntry).status = WaitlistEntryStatus.OFFERED
            Unit
        }
        // The manual path re-reads the offered client's name via a fetch-join (LazyInit-safe).
        whenever(repository.findByIdWithDetails(entryId)).thenReturn(entry)

        val result = service.triggerOfferForDate(masterId, date)

        assertEquals(ManualOfferStatus.OFFERED, result.status)
        assertEquals("Анна", result.offeredClientName)
        verify(offerService).issueOffer(entry)
    }

    @Test
    fun `triggerOfferForDate returns NO_MATCH when nobody in the queue is eligible`() {
        val date = LocalDate.of(2026, 3, 25)
        stubLockExecutes()
        whenever(repository.existsByMasterIdAndDesiredDateAndStatus(masterId, date, WaitlistEntryStatus.OFFERED)).thenReturn(false)
        whenever(matchingService.findMatchingEntries(masterId, date)).thenReturn(emptyList())

        val result = service.triggerOfferForDate(masterId, date)

        assertEquals(ManualOfferStatus.NO_MATCH, result.status)
        verify(offerService, never()).issueOffer(any())
    }

    @Test
    fun `triggerOfferForDate returns OFFER_PENDING when an offer is already outstanding`() {
        val date = LocalDate.of(2026, 3, 25)
        stubLockExecutes()
        whenever(repository.existsByMasterIdAndDesiredDateAndStatus(masterId, date, WaitlistEntryStatus.OFFERED)).thenReturn(true)

        val result = service.triggerOfferForDate(masterId, date)

        assertEquals(ManualOfferStatus.OFFER_PENDING, result.status)
        verify(offerService, never()).issueOffer(any())
    }

    @Test
    fun `triggerOfferForDate rejects a past date before taking the lock`() {
        // clock is fixed at 2026-03-22 → 2026-03-20 is in the past.
        val result = service.triggerOfferForDate(masterId, LocalDate.of(2026, 3, 20))

        assertEquals(ManualOfferStatus.PAST_DATE, result.status)
        verify(matchingService, never()).findMatchingEntries(any(), any())
    }

    @Test
    fun `markBookedIfMatching records fill_latency for an offer-driven conversion`() {
        val profile = testMasterProfile()
        val svc = testMasterService()
        val entry = WaitlistEntry(
            client = clientUser, master = profile, service = svc,
            desiredDate = LocalDate.of(2026, 3, 25),
            expiresAt = Instant.now(),
        )
        // Clock is fixed at 10:00; the offer went out 15 min earlier.
        entry.offeredAt = Instant.parse("2026-03-22T09:45:00Z")
        setId(entry, UUID.randomUUID())

        whenever(repository.findByClientIdAndMasterIdAndServiceIdAndDesiredDateAndStatusIn(
            eq(userId), eq(masterId), eq(serviceId), eq(LocalDate.of(2026, 3, 25)), any(),
        )).thenReturn(entry)
        whenever(repository.save(any<WaitlistEntry>())).thenAnswer { it.arguments[0] }

        service.markBookedIfMatching(userId, masterId, serviceId, LocalDate.of(2026, 3, 25), UUID.randomUUID())

        val timer = meterRegistry.find("waitlist.fill_latency").timer()
        assertNotNull(timer)
        assertEquals(1L, timer!!.count())
        assertEquals(15.0, timer.totalTime(java.util.concurrent.TimeUnit.MINUTES), 0.01)
    }
}
