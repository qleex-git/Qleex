package com.qlee.masters

import com.qlee.common.exception.BusinessRuleException
import com.qlee.common.exception.NotFoundException
import com.qlee.masters.dto.*
import com.qlee.masters.entity.MasterPortfolioPhoto
import com.qlee.masters.entity.MasterProfile
import com.qlee.masters.entity.MasterSchedule
import com.qlee.masters.entity.MasterService
import com.qlee.masters.enums.DayOfWeek
import com.qlee.masters.repository.MasterPortfolioPhotoRepository
import com.qlee.masters.repository.MasterProfileRepository
import com.qlee.masters.repository.MasterScheduleRepository
import com.qlee.masters.repository.MasterServiceRepository
import com.qlee.reviews.repository.ReviewRepository
import com.qlee.subscriptions.SubscriptionService
import com.qlee.testUser
import com.qlee.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.LocalTime
import java.util.*

@ExtendWith(MockitoExtension::class)
class MasterProfileServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var masterServiceRepository: MasterServiceRepository
    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository
    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository
    @Mock lateinit var reviewRepository: ReviewRepository
    @Mock lateinit var subscriptionService: SubscriptionService

    private lateinit var service: MasterProfileService

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val photoId = UUID.fromString("00000000-0000-0000-0000-000000000030")

    private fun testMasterProfile(user: com.qlee.users.entity.User = testUser(id = userId, role = Role.MASTER)): MasterProfile {
        val profile = MasterProfile(
            user = user,
            displayName = "Test Master",
            bio = "Bio text",
            city = "Moscow",
        )
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(
            master = master,
            name = "Haircut",
            priceKopecks = 200000,
            durationMinutes = 60,
        )
        setId(ms, serviceId)
        return ms
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    @BeforeEach
    fun setUp() {
        service = MasterProfileService(
            masterProfileRepository,
            masterServiceRepository,
            masterScheduleRepository,
            masterPortfolioPhotoRepository,
            reviewRepository,
            subscriptionService,
        )
    }

    // --- listMasters ---

    @Test
    fun `listMasters returns all active profiles when no city filter`() {
        val profile = testMasterProfile()
        val ms = testMasterService(profile)
        whenever(masterProfileRepository.findAllByIsActiveTrue()).thenReturn(listOf(profile))
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(listOf(ms))
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0L)

        val result = service.listMasters(null, null)

        assertEquals(1, result.size)
        assertEquals("Test Master", result[0].displayName)
        assertEquals(1, result[0].services.size)
        assertEquals("Haircut", result[0].services[0].title)
    }

    @Test
    fun `listMasters filters by city`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findAllByIsActiveTrueAndCityIgnoreCase("Moscow")).thenReturn(listOf(profile))
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0L)

        val result = service.listMasters("Moscow", null)

        assertEquals(1, result.size)
        verify(masterProfileRepository).findAllByIsActiveTrueAndCityIgnoreCase("Moscow")
    }

    @Test
    fun `listMasters filters by salonId`() {
        val salonId = UUID.fromString("00000000-0000-0000-0000-000000000050")
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findAllByIsActiveTrueAndSalonId(salonId)).thenReturn(listOf(profile))
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0L)

        val result = service.listMasters(null, salonId)

        assertEquals(1, result.size)
        verify(masterProfileRepository).findAllByIsActiveTrueAndSalonId(salonId)
    }

    @Test
    fun `listMasters sorts PREMIUM masters first`() {
        val user2 = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000003"), role = Role.MASTER)
        val proProfile = testMasterProfile()
        val regularProfile = MasterProfile(user = user2, displayName = "Regular", city = "Moscow")
        val regularId = UUID.fromString("00000000-0000-0000-0000-000000000011")
        setId(regularProfile, regularId)

        whenever(masterProfileRepository.findAllByIsActiveTrue()).thenReturn(listOf(regularProfile, proProfile))
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(any())).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(any())).thenReturn(null)
        whenever(reviewRepository.countByMasterId(any())).thenReturn(0L)
        whenever(subscriptionService.isPremiumMaster(masterId)).thenReturn(true)
        whenever(subscriptionService.isPremiumMaster(regularId)).thenReturn(false)

        val result = service.listMasters(null, null)

        assertEquals(2, result.size)
        assertTrue(result[0].isPremium)
        assertEquals("Test Master", result[0].displayName)
        assertFalse(result[1].isPremium)
        assertEquals("Regular", result[1].displayName)
    }

    // --- getMasterProfile ---

    @Test
    fun `getMasterProfile returns profile dto`() {
        val profile = testMasterProfile()
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(profile))
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0L)

        val result = service.getMasterProfile(masterId)

        assertEquals(masterId, result.id)
        assertEquals("Test Master", result.displayName)
    }

    @Test
    fun `getMasterProfile throws NotFoundException when not found`() {
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) { service.getMasterProfile(masterId) }
    }

    // --- getMyProfile ---

    @Test
    fun `getMyProfile returns profile for current user`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0L)

        val result = service.getMyProfile(user)

        assertEquals(masterId, result.id)
    }

    @Test
    fun `getMyProfile throws NotFoundException when no profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) { service.getMyProfile(user) }
    }

    // --- createProfile ---

    @Test
    fun `createProfile saves new profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "New Master", city = "SPB", bio = "Bio")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer {
            val p = it.arguments[0] as MasterProfile
            setId(p, masterId)
            p
        }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0L)

        val result = service.createProfile(user, dto)

        assertEquals("New Master", result.displayName)
        assertEquals("SPB", result.city)
        verify(masterProfileRepository).save(any<MasterProfile>())
    }

    @Test
    fun `createProfile throws when profile already exists`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "New Master", city = "SPB")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(testMasterProfile(user))

        assertThrows(BusinessRuleException::class.java) { service.createProfile(user, dto) }
    }

    // --- updateProfile ---

    @Test
    fun `updateProfile updates existing profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = UpsertMasterProfileDto(displayName = "Updated", city = "SPB", bio = "New bio")
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.arguments[0] }
        whenever(masterServiceRepository.findAllByMasterIdAndIsActiveTrue(masterId)).thenReturn(emptyList())
        whenever(masterScheduleRepository.findAllByMasterId(masterId)).thenReturn(emptyList())
        whenever(masterPortfolioPhotoRepository.findAllByMasterIdOrderBySortOrderAsc(masterId)).thenReturn(emptyList())
        whenever(reviewRepository.averageRatingByMasterId(masterId)).thenReturn(null)
        whenever(reviewRepository.countByMasterId(masterId)).thenReturn(0L)

        val result = service.updateProfile(user, dto)

        assertEquals("Updated", result.displayName)
        assertEquals("SPB", result.city)
    }

    @Test
    fun `updateProfile throws NotFoundException when no profile`() {
        val user = testUser(id = userId, role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.updateProfile(user, UpsertMasterProfileDto(displayName = "X", city = "Y"))
        }
    }

    // --- addService ---

    @Test
    fun `addService creates and returns service dto`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = CreateMasterServiceDto(title = "Coloring", price = 3000, durationMinutes = 90)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer {
            val s = it.arguments[0] as MasterService
            setId(s, serviceId)
            s
        }

        val result = service.addService(user, dto)

        assertEquals("Coloring", result.title)
        assertEquals(3000, result.price) // price in rubles
        assertEquals(90, result.durationMinutes)
    }

    @Test
    fun `addService converts price to kopecks`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer {
            val s = it.arguments[0] as MasterService
            setId(s, serviceId)
            s
        }

        service.addService(user, CreateMasterServiceDto(title = "Cut", price = 1500, durationMinutes = 30))

        verify(masterServiceRepository).save(argThat<MasterService> { priceKopecks == 150000 })
    }

    // --- updateService ---

    @Test
    fun `updateService updates and returns dto`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val ms = testMasterService(profile)
        val dto = CreateMasterServiceDto(title = "New Name", price = 5000, durationMinutes = 120)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(ms)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        val result = service.updateService(user, serviceId, dto)

        assertEquals("New Name", result.title)
        assertEquals(5000, result.price)
    }

    @Test
    fun `updateService throws NotFoundException for unknown service`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.updateService(user, serviceId, CreateMasterServiceDto("X", 100, 30))
        }
    }

    // --- deleteService ---

    @Test
    fun `deleteService soft-deletes by setting isActive to false`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val ms = testMasterService(profile)
        assertTrue(ms.isActive)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(ms)
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        service.deleteService(user, serviceId)

        assertFalse(ms.isActive)
        verify(masterServiceRepository).save(ms)
    }

    // --- replaceSchedule ---

    @Test
    fun `replaceSchedule deletes old and saves new`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = UpsertScheduleDto(
            slots = listOf(
                ScheduleSlotDto(DayOfWeek.MONDAY, LocalTime.of(9, 0), LocalTime.of(18, 0)),
                ScheduleSlotDto(DayOfWeek.TUESDAY, LocalTime.of(10, 0), LocalTime.of(17, 0)),
            )
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterScheduleRepository.save(any<MasterSchedule>())).thenAnswer {
            val s = it.arguments[0] as MasterSchedule
            setId(s, UUID.randomUUID())
            s
        }

        val result = service.replaceSchedule(user, dto)

        assertEquals(2, result.size)
        verify(masterScheduleRepository).deleteAllByMasterId(masterId)
        verify(masterScheduleRepository, times(2)).save(any<MasterSchedule>())
    }

    @Test
    fun `replaceSchedule throws when end time is before start time`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = UpsertScheduleDto(
            slots = listOf(ScheduleSlotDto(DayOfWeek.MONDAY, LocalTime.of(18, 0), LocalTime.of(9, 0)))
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)

        assertThrows(BusinessRuleException::class.java) { service.replaceSchedule(user, dto) }
    }

    @Test
    fun `replaceSchedule throws when end equals start`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = UpsertScheduleDto(
            slots = listOf(ScheduleSlotDto(DayOfWeek.MONDAY, LocalTime.of(10, 0), LocalTime.of(10, 0)))
        )
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)

        assertThrows(BusinessRuleException::class.java) { service.replaceSchedule(user, dto) }
    }

    // --- addPortfolioPhoto ---

    @Test
    fun `addPortfolioPhoto saves and returns dto`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val dto = AddPortfolioPhotoDto(url = "https://example.com/photo.jpg", sortOrder = 1)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.countByMasterId(masterId)).thenReturn(5)
        whenever(masterPortfolioPhotoRepository.save(any<MasterPortfolioPhoto>())).thenAnswer {
            val p = it.arguments[0] as MasterPortfolioPhoto
            setId(p, photoId)
            p
        }

        val result = service.addPortfolioPhoto(user, dto)

        assertEquals(photoId, result.id)
        assertEquals("https://example.com/photo.jpg", result.url)
        assertEquals(1, result.sortOrder)
    }

    @Test
    fun `addPortfolioPhoto throws when limit reached`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.countByMasterId(masterId)).thenReturn(20)

        assertThrows(BusinessRuleException::class.java) {
            service.addPortfolioPhoto(user, AddPortfolioPhotoDto(url = "https://example.com/x.jpg"))
        }
    }

    // --- deletePortfolioPhoto ---

    @Test
    fun `deletePortfolioPhoto deletes photo`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        val photo = MasterPortfolioPhoto(master = profile, url = "url", sortOrder = 0)
        setId(photo, photoId)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, masterId)).thenReturn(photo)

        service.deletePortfolioPhoto(user, photoId)

        verify(masterPortfolioPhotoRepository).delete(photo)
    }

    @Test
    fun `deletePortfolioPhoto throws when photo not found`() {
        val user = testUser(id = userId, role = Role.MASTER)
        val profile = testMasterProfile(user)
        whenever(masterProfileRepository.findByUserId(userId)).thenReturn(profile)
        whenever(masterPortfolioPhotoRepository.findByIdAndMasterId(photoId, masterId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) { service.deletePortfolioPhoto(user, photoId) }
    }
}
