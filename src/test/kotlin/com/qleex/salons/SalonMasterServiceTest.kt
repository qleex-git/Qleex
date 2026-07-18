package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.reviews.repository.SalonMasterRatingProjection
import com.qleex.salons.dto.AssignSalonServiceDto
import com.qleex.salons.dto.CreateSalonMasterDto
import com.qleex.salons.dto.SalonMasterScheduleDto
import com.qleex.salons.dto.UpdateSalonMasterDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.entity.SalonMasterSchedule
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonServiceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.*
import com.qleex.salons.entity.SalonMasterService as SalonMasterServiceEntity
import com.qleex.salons.entity.SalonService as SalonServiceEntity

@ExtendWith(MockitoExtension::class)
class SalonMasterServiceTest {

    @Mock lateinit var salonRepository: SalonRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var scheduleRepository: SalonMasterScheduleRepository

    @Mock lateinit var serviceRepository: SalonMasterServiceRepository

    @Mock lateinit var salonServiceRepository: SalonServiceRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var reviewRepository: ReviewRepository

    private val fixedClock = Clock.fixed(Instant.parse("2025-06-01T12:00:00Z"), ZoneOffset.UTC)
    private lateinit var service: SalonMasterService

    private val ownerId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000060")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testOwner() = testUser(id = ownerId, role = Role.MASTER)

    private fun testSalon(): Salon {
        val salon = Salon(name = "Test Salon", owner = testOwner())
        setId(salon, salonId)
        return salon
    }

    private fun testSalonMaster(salon: Salon = testSalon()): SalonMaster {
        val master = SalonMaster(salon = salon, displayName = "Анна", bio = "Колорист", sortOrder = 0)
        setId(master, masterId)
        return master
    }

    @BeforeEach
    fun setUp() {
        service = SalonMasterService(
            salonRepository, salonMasterRepository, scheduleRepository, serviceRepository,
            salonServiceRepository, masterProfileRepository, masterServiceRepository,
            reviewRepository, fixedClock,
        )
    }

    private fun ratingRow(id: UUID, avg: Double?, count: Long) =
        object : SalonMasterRatingProjection {
            override fun getSalonMasterId() = id
            override fun getAvgRating() = avg
            override fun getReviewCount() = count
        }

    @Test
    fun `createMaster creates and returns new salon master`() {
        val salon = testSalon()
        val owner = testOwner()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonMasterRepository.countBySalonId(salonId)).thenReturn(0)
        whenever(salonMasterRepository.save(any<SalonMaster>())).thenAnswer { invocation ->
            val saved = invocation.getArgument<SalonMaster>(0)
            setId(saved, masterId)
            saved
        }

        val dto = CreateSalonMasterDto(displayName = "Мария", bio = "Парикмахер")
        val result = service.createMaster(owner, dto)

        assertEquals("Мария", result.displayName)
        assertEquals("Парикмахер", result.bio)
        assertTrue(result.schedule.isEmpty())
        assertTrue(result.services.isEmpty())
    }

    @Test
    fun `createMaster throws when max masters reached`() {
        val salon = testSalon()
        val owner = testOwner()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonMasterRepository.countBySalonId(salonId)).thenReturn(20)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.createMaster(owner, CreateSalonMasterDto(displayName = "Extra"))
        }
        assertTrue(ex.message!!.contains("20"))
    }

    @Test
    fun `createMaster throws NotFoundException when owner has no salon`() {
        val owner = testOwner()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.createMaster(owner, CreateSalonMasterDto(displayName = "Test"))
        }
    }

    @Test
    fun `updateMaster updates fields`() {
        val salon = testSalon()
        val master = testSalonMaster(salon)
        val owner = testOwner()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonMasterRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(scheduleRepository.findAllBySalonMasterId(masterId)).thenReturn(emptyList())
        whenever(serviceRepository.findAllBySalonMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())

        val result = service.updateMaster(owner, masterId, UpdateSalonMasterDto(displayName = "Анна+", bio = "Стилист"))

        assertEquals("Анна+", result.displayName)
        assertEquals("Стилист", result.bio)
    }

    @Test
    fun `updateMaster throws when master belongs to different salon`() {
        val salon = testSalon()
        val otherSalon = Salon(name = "Other", owner = testOwner())
        setId(otherSalon, UUID.randomUUID())
        val master = testSalonMaster(otherSalon)
        val owner = testOwner()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonMasterRepository.findById(masterId)).thenReturn(Optional.of(master))

        assertThrows(NotFoundException::class.java) {
            service.updateMaster(owner, masterId, UpdateSalonMasterDto(displayName = "X"))
        }
    }

    @Test
    fun `deactivateMaster sets isActive to false`() {
        val salon = testSalon()
        val master = testSalonMaster(salon)
        val owner = testOwner()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonMasterRepository.findById(masterId)).thenReturn(Optional.of(master))

        service.deactivateMaster(owner, masterId)

        assertFalse(master.isActive)
    }

    @Test
    fun `replaceSchedule replaces all slots`() {
        val salon = testSalon()
        val master = testSalonMaster(salon)
        val owner = testOwner()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonMasterRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(scheduleRepository.save(any<SalonMasterSchedule>())).thenAnswer { it.getArgument(0) }

        val slots = listOf(
            SalonMasterScheduleDto(DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(18, 0)),
            SalonMasterScheduleDto(DayOfWeek.TUESDAY, LocalTime.of(10, 0), LocalTime.of(19, 0)),
        )
        val result = service.replaceSchedule(owner, masterId, slots)

        assertEquals(2, result.size)
        verify(scheduleRepository).deleteAllBySalonMasterId(masterId)
    }

    @Test
    fun `replaceSchedule throws when endTime not after startTime`() {
        val salon = testSalon()
        val master = testSalonMaster(salon)
        val owner = testOwner()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonMasterRepository.findById(masterId)).thenReturn(Optional.of(master))

        val slots = listOf(
            SalonMasterScheduleDto(DayOfWeek.MONDAY, LocalTime.of(18, 0), LocalTime.of(9, 0)),
        )
        assertThrows(BusinessRuleException::class.java) {
            service.replaceSchedule(owner, masterId, slots)
        }
    }

    @Test
    fun `replaceServices deactivates old and creates new from catalog`() {
        val salon = testSalon()
        val master = testSalonMaster(salon)
        val owner = testOwner()
        val catalogServiceId = UUID.fromString("00000000-0000-0000-0000-000000000070")
        val catalogService = SalonServiceEntity(
            salon = salon, name = "Стрижка", priceKopecks = 150000, durationMinutes = 60,
        )
        setId(catalogService, catalogServiceId)

        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonMasterRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceRepository.findAllBySalonMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(salonServiceRepository.findById(catalogServiceId)).thenReturn(Optional.of(catalogService))
        whenever(serviceRepository.save(any<SalonMasterServiceEntity>())).thenAnswer { it.getArgument(0) }
        // owner has no MasterProfile → FK resolution skipped → masterService stays null
        whenever(masterProfileRepository.findByUserId(ownerId)).thenReturn(null)

        val assignments = listOf(
            AssignSalonServiceDto(salonServiceId = catalogServiceId),
        )
        val result = service.replaceServices(owner, masterId, assignments)

        assertEquals(1, result.size)
        assertEquals("Стрижка", result[0].name)
        // DTO exposes price in rubles (storage in kopecks / 100)
        assertEquals(1500, result[0].price)
        assertEquals(catalogServiceId, result[0].salonServiceId)
    }

    @Test
    fun `replaceServices resolves masterService FK by name and duration at assignment time`() {
        // Phase 12 audit-2026-05-09: FK resolved at admin assignment time, not at booking time.
        val salon = testSalon()
        val master = testSalonMaster(salon)
        val owner = testOwner()
        val catalogServiceId = UUID.fromString("00000000-0000-0000-0000-000000000070")
        val profileId = UUID.fromString("00000000-0000-0000-0000-000000000080")
        val masterServiceId = UUID.fromString("00000000-0000-0000-0000-000000000090")

        val catalogService = SalonServiceEntity(
            salon = salon, name = "Стрижка", priceKopecks = 150000, durationMinutes = 60,
        )
        setId(catalogService, catalogServiceId)

        val ownerProfile = mock<com.qleex.masters.entity.MasterProfile>()
        whenever(ownerProfile.id).thenReturn(profileId)

        val masterService = mock<MasterService>()
        whenever(masterService.name).thenReturn("Стрижка")
        whenever(masterService.durationMinutes).thenReturn(60)

        val captor = org.mockito.ArgumentCaptor.forClass(SalonMasterServiceEntity::class.java)

        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonMasterRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(serviceRepository.findAllBySalonMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(salonServiceRepository.findById(catalogServiceId)).thenReturn(Optional.of(catalogService))
        whenever(masterProfileRepository.findByUserId(ownerId)).thenReturn(ownerProfile)
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(profileId)).thenReturn(listOf(masterService))
        whenever(serviceRepository.save(any<SalonMasterServiceEntity>())).thenAnswer { it.getArgument(0) }

        service.replaceServices(owner, masterId, listOf(AssignSalonServiceDto(salonServiceId = catalogServiceId)))

        verify(serviceRepository).save(captor.capture())
        assertEquals(masterService, captor.value.masterService,
            "masterService FK should be resolved at assignment time, not left null")
    }

    @Test
    fun `listMasters returns active masters with schedules and services`() {
        val salon = testSalon()
        val master = testSalonMaster(salon)
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)).thenReturn(listOf(master))
        whenever(scheduleRepository.findAllBySalonMasterIdIn(listOf(masterId))).thenReturn(emptyList())
        whenever(serviceRepository.findAllBySalonMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = service.listMasters(salonId)

        assertEquals(1, result.size)
        assertEquals("Анна", result[0].displayName)
    }

    @Test
    fun `listMasters populates rating and reviewCount from approved reviews`() {
        val salon = testSalon()
        val rated = testSalonMaster(salon)
        val unratedId = UUID.fromString("00000000-0000-0000-0000-000000000061")
        val unrated = SalonMaster(salon = salon, displayName = "Борис", sortOrder = 1)
        setId(unrated, unratedId)

        val ids = listOf(masterId, unratedId)
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(rated, unrated))
        whenever(scheduleRepository.findAllBySalonMasterIdIn(ids)).thenReturn(emptyList())
        whenever(serviceRepository.findAllBySalonMasterIdInAndIsActiveTrue(ids)).thenReturn(emptyList())
        // Only the rated master has an aggregate row; the other is absent → null / 0.
        whenever(reviewRepository.ratingsBySalonMasterIdIn(ids))
            .thenReturn(listOf(ratingRow(masterId, 4.5, 8L)))

        val result = service.listMasters(salonId)

        val ratedDto = result.first { it.id == masterId }
        val unratedDto = result.first { it.id == unratedId }
        assertEquals(4.5, ratedDto.rating)
        assertEquals(8L, ratedDto.reviewCount)
        assertNull(unratedDto.rating, "master without approved reviews has null rating")
        assertEquals(0L, unratedDto.reviewCount)
    }

    @Test
    fun `listPublicMasters throws NotFoundException for inactive salon`() {
        val salon = testSalon()
        salon.isActive = false
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))

        assertThrows(NotFoundException::class.java) {
            service.listPublicMasters(salonId)
        }
    }

    @Test
    fun `listPublicMasters returns masters for active salon`() {
        val salon = testSalon()
        val master = testSalonMaster(salon)
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)).thenReturn(listOf(master))
        whenever(scheduleRepository.findAllBySalonMasterIdIn(listOf(masterId))).thenReturn(emptyList())
        whenever(serviceRepository.findAllBySalonMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = service.listPublicMasters(salonId)

        assertEquals(1, result.size)
    }
}
