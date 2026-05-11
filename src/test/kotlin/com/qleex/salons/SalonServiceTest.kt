package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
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
import java.util.*

@ExtendWith(MockitoExtension::class)
class SalonServiceTest {

    @Mock lateinit var salonRepository: SalonRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var salonMasterServiceRepository: SalonMasterServiceRepository

    @Mock lateinit var reviewRepository: ReviewRepository

    private lateinit var service: SalonService

    private val ownerId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testSalon(owner: com.qleex.users.entity.User = testUser(id = ownerId, role = Role.MASTER)): Salon {
        val salon = Salon(name = "Test Salon", owner = owner)
        setId(salon, salonId)
        return salon
    }

    private fun testMasterProfile(): MasterProfile {
        val user = testUser(id = masterUserId, role = Role.MASTER)
        val profile = MasterProfile(user = user, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    @BeforeEach
    fun setUp() {
        service = SalonService(salonRepository, masterProfileRepository, salonMasterRepository, salonMasterServiceRepository, reviewRepository, Clock.systemUTC())
    }

    // --- getSalon ---

    @Test
    fun `getSalon returns salon dto`() {
        val salon = testSalon()
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))
        whenever(masterProfileRepository.countBySalonId(salonId)).thenReturn(3)
        whenever(reviewRepository.averageRatingBySalonId(salonId)).thenReturn(4.5)
        whenever(reviewRepository.countApprovedBySalonId(salonId)).thenReturn(10)

        val result = service.getSalon(salonId)

        assertEquals(salonId, result.id)
        assertEquals("Test Salon", result.name)
        assertEquals(3, result.masterCount)
        assertEquals(4.5, result.avgRating)
        assertEquals(10, result.reviewCount)
    }

    @Test
    fun `getSalon throws NotFoundException when not found`() {
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.empty())

        assertThrows(NotFoundException::class.java) { service.getSalon(salonId) }
    }

    // --- getMySalon ---

    @Test
    fun `getMySalon returns salon for owner`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val salon = testSalon(owner)
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(masterProfileRepository.countBySalonId(salonId)).thenReturn(1)

        val result = service.getMySalon(owner)

        assertEquals(salonId, result.id)
        assertEquals("Test Salon", result.name)
    }

    @Test
    fun `getMySalon throws NotFoundException when no salon`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) { service.getMySalon(owner) }
    }

    // --- createSalon ---

    @Test
    fun `createSalon saves and returns salon dto`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val dto = com.qleex.salons.dto.CreateSalonDto(name = "New Salon", logoUrl = "https://logo.png")
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(null)
        whenever(salonRepository.save(any<Salon>())).thenAnswer {
            val s = it.arguments[0] as Salon
            setId(s, salonId)
            s
        }

        val result = service.createSalon(owner, dto)

        assertEquals("New Salon", result.name)
        assertEquals("https://logo.png", result.logoUrl)
        assertEquals(0, result.masterCount)
        verify(salonRepository).save(any<Salon>())
    }

    @Test
    fun `createSalon throws when salon already exists`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val dto = com.qleex.salons.dto.CreateSalonDto(name = "Another Salon")
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(testSalon(owner))

        assertThrows(BusinessRuleException::class.java) { service.createSalon(owner, dto) }
    }

    // --- updateSalon ---

    @Test
    fun `updateSalon updates and returns salon dto`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val salon = testSalon(owner)
        val dto = com.qleex.salons.dto.UpdateSalonDto(name = "Updated Salon", primaryColor = "#FF0000")
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(salonRepository.save(any<Salon>())).thenAnswer { it.arguments[0] }
        whenever(masterProfileRepository.countBySalonId(salonId)).thenReturn(2)

        val result = service.updateSalon(owner, dto)

        assertEquals("Updated Salon", result.name)
        assertEquals("#FF0000", result.primaryColor)
        assertEquals(2, result.masterCount)
    }

    @Test
    fun `updateSalon throws NotFoundException when no salon`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.updateSalon(owner, com.qleex.salons.dto.UpdateSalonDto(name = "X"))
        }
    }

    // --- inviteMaster ---

    @Test
    fun `inviteMaster assigns salon to master profile`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val salon = testSalon(owner)
        val profile = testMasterProfile()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)

        service.inviteMaster(owner, masterUserId)

        assertEquals(salon, profile.salon)
        verify(masterProfileRepository).save(profile)
    }

    @Test
    fun `inviteMaster throws when master already belongs to a salon`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val salon = testSalon(owner)
        val profile = testMasterProfile()
        profile.salon = salon
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)

        assertThrows(BusinessRuleException::class.java) { service.inviteMaster(owner, masterUserId) }
    }

    @Test
    fun `inviteMaster throws when master profile not found`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val salon = testSalon(owner)
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) { service.inviteMaster(owner, masterUserId) }
    }

    // --- removeMaster ---

    @Test
    fun `removeMaster clears salon from master profile`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val salon = testSalon(owner)
        val profile = testMasterProfile()
        profile.salon = salon
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)

        service.removeMaster(owner, masterUserId)

        assertNull(profile.salon)
        verify(masterProfileRepository).save(profile)
    }

    @Test
    fun `removeMaster throws when master does not belong to this salon`() {
        val owner = testUser(id = ownerId, role = Role.MASTER)
        val salon = testSalon(owner)
        val profile = testMasterProfile()
        // profile.salon is null — not in this salon
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)

        assertThrows(BusinessRuleException::class.java) { service.removeMaster(owner, masterUserId) }
    }
}
