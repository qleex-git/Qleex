package com.qleex.masters

import com.qleex.auth.AccountContext
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.*
import com.qleex.masters.entity.MasterPortfolioPhoto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.enums.MasterSort
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.masters.repository.MasterSearchProjection
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.common.outbox.OutboxService
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.storage.StorageService
import com.qleex.subscriptions.SubscriptionService
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.mockito.kotlin.*
import java.time.LocalTime
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MasterProfileServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var masterServiceRepository: MasterServiceRepository
    @Mock lateinit var masterScheduleRepository: MasterScheduleRepository
    @Mock lateinit var masterPortfolioPhotoRepository: MasterPortfolioPhotoRepository
    @Mock lateinit var reviewRepository: ReviewRepository
    @Mock lateinit var outboxService: OutboxService
    @Mock lateinit var storageService: StorageService
    @Mock lateinit var subscriptionService: SubscriptionService

    private lateinit var service: MasterProfileService

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val photoId = UUID.fromString("00000000-0000-0000-0000-000000000030")

    private fun testMasterProfile(user: com.qleex.users.entity.User = testUser(id = userId, role = Role.MASTER)): MasterProfile {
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

    private fun mockProjection(
        id: UUID = masterId,
        displayName: String = "Test Master",
        avatarUrl: String? = null,
        bio: String? = "Bio text",
        city: String = "Moscow",
        isFeatured: Boolean = false,
        salonId: UUID? = null,
        salonName: String? = null,
        avgRating: Double = 0.0,
        reviewCount: Long = 0,
        isPremium: Boolean = false,
    ): MasterSearchProjection = mock {
        on { getId() } doReturn id
        on { getDisplayName() } doReturn displayName
        on { getAvatarUrl() } doReturn avatarUrl
        on { getBio() } doReturn bio
        on { getCity() } doReturn city
        on { getIsFeatured() } doReturn isFeatured
        on { getSalonId() } doReturn salonId
        on { getSalonName() } doReturn salonName
        on { getAvgRating() } doReturn avgRating
        on { getReviewCount() } doReturn reviewCount
        on { getIsPremium() } doReturn isPremium
    }

    @BeforeEach
    fun setUp() {
        whenever(subscriptionService.isPremiumMaster(any())).thenReturn(false)
        service = MasterProfileService(
            masterProfileRepository,
            masterServiceRepository,
            masterScheduleRepository,
            masterPortfolioPhotoRepository,
            reviewRepository,
            outboxService,
            storageService,
            subscriptionService,
        )
    }

    // --- listMasters ---

    @Test
    fun `listMasters returns results from search query`() {
        val projection = mockProjection()
        val ms = testMasterService()
        whenever(masterProfileRepository.searchMasters(null, null, null, "DEFAULT")).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(listOf(ms))

        val result = service.listMasters(null, null, null, MasterSort.DEFAULT)

        assertEquals(1, result.size)
        assertEquals("Test Master", result[0].displayName)
        assertEquals(1, result[0].services.size)
        assertEquals("Haircut", result[0].services[0].title)
    }

    @Test
    fun `listMasters passes query param to repository`() {
        whenever(masterProfileRepository.searchMasters(eq("маник"), isNull(), isNull(), eq("DEFAULT"))).thenReturn(emptyList())

        service.listMasters(null, null, "маник", MasterSort.DEFAULT)

        verify(masterProfileRepository).searchMasters("маник", null, null, "DEFAULT")
    }

    @Test
    fun `listMasters passes city and salonId to repository`() {
        val salonId = UUID.fromString("00000000-0000-0000-0000-000000000050")
        whenever(masterProfileRepository.searchMasters(isNull(), eq("Moscow"), eq(salonId), eq("DEFAULT"))).thenReturn(emptyList())

        service.listMasters("Moscow", salonId, null, MasterSort.DEFAULT)

        verify(masterProfileRepository).searchMasters(null, "Moscow", salonId, "DEFAULT")
    }

    @Test
    fun `listMasters passes sort param to repository`() {
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("RATING"))).thenReturn(emptyList())

        service.listMasters(null, null, null, MasterSort.RATING)

        verify(masterProfileRepository).searchMasters(null, null, null, "RATING")
    }

    @Test
    fun `listMasters trims blank query to null`() {
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"))).thenReturn(emptyList())

        service.listMasters(null, null, "  ", MasterSort.DEFAULT)

        verify(masterProfileRepository).searchMasters(null, null, null, "DEFAULT")
    }

    @Test
    fun `listMasters batch loads services for all masters`() {
        val id2 = UUID.fromString("00000000-0000-0000-0000-000000000011")
        val p1 = mockProjection(id = masterId, displayName = "Master 1")
        val p2 = mockProjection(id = id2, displayName = "Master 2")
        val ms1 = testMasterService()
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"))).thenReturn(listOf(p1, p2))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId, id2))).thenReturn(listOf(ms1))

        val result = service.listMasters(null, null, null, MasterSort.DEFAULT)

        assertEquals(2, result.size)
        assertEquals(1, result[0].services.size)
        assertEquals(0, result[1].services.size)
        verify(masterServiceRepository).findAllByMasterIdInAndIsActiveTrue(listOf(masterId, id2))
    }

    @Test
    fun `listMasters returns isFeatured from projection`() {
        val projection = mockProjection(isFeatured = true)
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"))).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = service.listMasters(null, null, null, MasterSort.DEFAULT)

        assertTrue(result[0].isFeatured)
    }

    @Test
    fun `listMasters returns isPremium from projection`() {
        val projection = mockProjection(isPremium = true)
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"))).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = service.listMasters(null, null, null, MasterSort.DEFAULT)

        assertTrue(result[0].isPremium)
    }

    @Test
    fun `listMasters returns avgRating null when zero`() {
        val projection = mockProjection(avgRating = 0.0)
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"))).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = service.listMasters(null, null, null, MasterSort.DEFAULT)

        assertNull(result[0].averageRating)
    }

    @Test
    fun `listMasters returns avgRating when non-zero`() {
        val projection = mockProjection(avgRating = 4.5)
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"))).thenReturn(listOf(projection))
        whenever(masterServiceRepository.findAllByMasterIdInAndIsActiveTrue(listOf(masterId))).thenReturn(emptyList())

        val result = service.listMasters(null, null, null, MasterSort.DEFAULT)

        assertEquals(4.5, result[0].averageRating)
    }

    @Test
    fun `listMasters returns empty list when no results`() {
        whenever(masterProfileRepository.searchMasters(isNull(), isNull(), isNull(), eq("DEFAULT"))).thenReturn(emptyList())

        val result = service.listMasters(null, null, null, MasterSort.DEFAULT)

        assertTrue(result.isEmpty())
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

    // --- I25-A0: account context guard ---

    @Test
    fun `createProfile with CLIENT accountContext throws`() {
        val user = testUser(id = userId, role = Role.CLIENT, accountContext = AccountContext.CLIENT)
        val dto = UpsertMasterProfileDto(displayName = "Master", city = "Moscow")

        assertThrows(IllegalArgumentException::class.java) { service.createProfile(user, dto) }
    }

    @Test
    fun `createProfile with MASTER accountContext succeeds`() {
        val user = testUser(id = userId, role = Role.MASTER, accountContext = AccountContext.MASTER)
        val dto = UpsertMasterProfileDto(displayName = "Master", city = "Moscow")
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

        assertEquals("Master", result.displayName)
    }
}
