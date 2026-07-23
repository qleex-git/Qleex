package com.qleex.salons

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.dto.CreateSalonResourceDto
import com.qleex.salons.dto.UpdateSalonResourceDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonResource
import com.qleex.salons.enums.SalonResourceKind
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonResourceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.Optional

@ExtendWith(MockitoExtension::class)
class SalonResourceServiceTest {

    @Mock lateinit var salonRepository: SalonRepository

    @Mock lateinit var resourceRepository: SalonResourceRepository

    private val fixedClock = Clock.fixed(Instant.parse("2025-06-01T12:00:00Z"), ZoneOffset.UTC)
    private lateinit var service: SalonResourceService

    private val ownerId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val otherOwnerId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000050")
    private val otherSalonId = UUID.fromString("00000000-0000-0000-0000-000000000051")
    private val resourceId = UUID.fromString("00000000-0000-0000-0000-000000000070")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testOwner() = testUser(id = ownerId, role = Role.MASTER)

    private fun testSalon(id: UUID = salonId, ownerUserId: UUID = ownerId): Salon {
        val salon = Salon(name = "Test Salon", owner = testUser(id = ownerUserId, role = Role.MASTER))
        setId(salon, id)
        return salon
    }

    private fun testResource(salon: Salon = testSalon()): SalonResource {
        val r = SalonResource(salon = salon, name = "Кабинет 1", kind = SalonResourceKind.ROOM, sortOrder = 0)
        setId(r, resourceId)
        return r
    }

    @BeforeEach
    fun setUp() {
        service = SalonResourceService(salonRepository, resourceRepository, fixedClock)
    }

    @Test
    fun `createResource creates and returns a new resource`() {
        val salon = testSalon()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(resourceRepository.countBySalonIdAndIsActiveTrue(salonId)).thenReturn(0)
        whenever(resourceRepository.save(any<SalonResource>())).thenAnswer { inv ->
            val saved = inv.getArgument<SalonResource>(0)
            setId(saved, resourceId)
            saved
        }

        val result = service.createResource(
            testOwner(),
            CreateSalonResourceDto(name = "  Лазер  ", kind = SalonResourceKind.EQUIPMENT),
        )

        assertEquals("Лазер", result.name) // trimmed
        assertEquals(SalonResourceKind.EQUIPMENT, result.kind)
        assertTrue(result.active)
        assertEquals(0, result.sortOrder)
    }

    @Test
    fun `createResource throws when the per-salon cap is reached`() {
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(testSalon())
        whenever(resourceRepository.countBySalonIdAndIsActiveTrue(salonId))
            .thenReturn(SalonResourceService.MAX_RESOURCES_PER_SALON)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.createResource(testOwner(), CreateSalonResourceDto(name = "Extra"))
        }
        assertTrue(ex.message!!.contains(SalonResourceService.MAX_RESOURCES_PER_SALON.toString()))
    }

    @Test
    fun `createResource throws NotFoundException when the owner has no salon`() {
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.createResource(testOwner(), CreateSalonResourceDto(name = "Кабинет"))
        }
    }

    @Test
    fun `updateResource updates fields on the owner's resource`() {
        val salon = testSalon()
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(resourceRepository.findById(resourceId)).thenReturn(Optional.of(testResource(salon)))
        whenever(resourceRepository.save(any<SalonResource>())).thenAnswer { it.getArgument<SalonResource>(0) }

        val result = service.updateResource(
            testOwner(),
            resourceId,
            UpdateSalonResourceDto(name = "Кабинет 2", kind = SalonResourceKind.EQUIPMENT, active = false),
        )

        assertEquals("Кабинет 2", result.name)
        assertEquals(SalonResourceKind.EQUIPMENT, result.kind)
        assertFalse(result.active)
    }

    @Test
    fun `updateResource reactivation is blocked when the salon is at the cap`() {
        val salon = testSalon()
        val inactive = testResource(salon).apply { isActive = false }
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(resourceRepository.findById(resourceId)).thenReturn(Optional.of(inactive))
        whenever(resourceRepository.countBySalonIdAndIsActiveTrue(salonId))
            .thenReturn(SalonResourceService.MAX_RESOURCES_PER_SALON)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.updateResource(testOwner(), resourceId, UpdateSalonResourceDto(active = true))
        }
        assertTrue(ex.message!!.contains(SalonResourceService.MAX_RESOURCES_PER_SALON.toString()))
        assertFalse(inactive.isActive) // not flipped
    }

    @Test
    fun `updateResource refuses a resource belonging to another salon`() {
        // Owner's own salon is salonId; the resource belongs to otherSalonId → not found.
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(testSalon())
        whenever(resourceRepository.findById(resourceId))
            .thenReturn(Optional.of(testResource(testSalon(id = otherSalonId, ownerUserId = otherOwnerId))))

        assertThrows(NotFoundException::class.java) {
            service.updateResource(testOwner(), resourceId, UpdateSalonResourceDto(name = "Hijack"))
        }
    }

    @Test
    fun `deactivateResource soft-deletes the resource`() {
        val salon = testSalon()
        val resource = testResource(salon)
        whenever(salonRepository.findByOwnerId(ownerId)).thenReturn(salon)
        whenever(resourceRepository.findById(resourceId)).thenReturn(Optional.of(resource))
        whenever(resourceRepository.save(any<SalonResource>())).thenAnswer { it.getArgument<SalonResource>(0) }

        service.deactivateResource(testOwner(), resourceId)

        assertFalse(resource.isActive)
    }
}
