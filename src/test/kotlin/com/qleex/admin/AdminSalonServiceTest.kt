package com.qleex.admin

import com.qleex.audit.AuditService
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class AdminSalonServiceTest {

    @Mock lateinit var salonRepository: SalonRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var auditService: AuditService

    private val fixedClock = Clock.fixed(Instant.parse("2025-06-01T12:00:00Z"), ZoneOffset.UTC)

    private lateinit var service: AdminSalonService

    private val adminId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val ownerId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000100")
    private val salon2Id = UUID.fromString("00000000-0000-0000-0000-000000000101")

    private val admin = testUser(id = adminId, role = Role.ADMIN, name = "Admin")
    private val owner = testUser(id = ownerId, role = Role.MASTER, name = "Owner")

    @BeforeEach
    fun setUp() {
        service = AdminSalonService(salonRepository, salonMasterRepository, auditService, fixedClock)
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun sampleSalon(id: UUID = salonId, name: String = "Test Salon", isActive: Boolean = true): Salon =
        Salon(name = name, owner = owner, isActive = isActive).apply { setId(this, id) }

    private fun sampleMaster(salon: Salon, mid: UUID, displayName: String = "Master", active: Boolean = true): SalonMaster =
        SalonMaster(salon = salon, displayName = displayName, isActive = active).apply { setId(this, mid) }

    // ── listSalons ─────────────────────────────────────────────────────────────

    @Test
    fun `listSalons returns empty page when no salons`() {
        whenever(salonRepository.findAll(any<PageRequest>())).thenReturn(PageImpl(emptyList()))

        val result = service.listSalons(0, 20, null)

        assertTrue(result.content.isEmpty())
        verify(salonMasterRepository, never()).countsBySalonIds(any())
    }

    @Test
    fun `listSalons batches master counts via single query (no N+1)`() {
        val s1 = sampleSalon(salonId, "Alpha")
        val s2 = sampleSalon(salon2Id, "Beta")
        whenever(salonRepository.findAll(any<PageRequest>())).thenReturn(PageImpl(listOf(s1, s2)))
        whenever(salonMasterRepository.countsBySalonIds(any())).thenReturn(
            listOf(arrayOf<Any>(salonId, 5L), arrayOf<Any>(salon2Id, 2L)),
        )

        val result = service.listSalons(0, 20, null)

        assertEquals(2, result.content.size)
        assertEquals(5, result.content[0].masterCount)
        assertEquals(2, result.content[1].masterCount)
        // CRITICAL: must call counts ONCE, not per-salon
        verify(salonMasterRepository, times(1)).countsBySalonIds(any())
        verify(salonMasterRepository, never()).countBySalonId(any())
    }

    @Test
    fun `listSalons defaults masterCount to 0 when salon has no masters`() {
        val s1 = sampleSalon(salonId, "Empty")
        whenever(salonRepository.findAll(any<PageRequest>())).thenReturn(PageImpl(listOf(s1)))
        whenever(salonMasterRepository.countsBySalonIds(any())).thenReturn(emptyList())

        val result = service.listSalons(0, 20, null)

        assertEquals(0, result.content[0].masterCount)
    }

    @Test
    fun `listSalons uses search query when q is provided`() {
        val s1 = sampleSalon(salonId, "Beauty")
        whenever(salonRepository.findAllByNameContainingIgnoreCase(eq("beauty"), any<PageRequest>()))
            .thenReturn(PageImpl(listOf(s1)))
        whenever(salonMasterRepository.countsBySalonIds(any())).thenReturn(emptyList())

        service.listSalons(0, 20, "  beauty  ") // should be trimmed

        verify(salonRepository).findAllByNameContainingIgnoreCase(eq("beauty"), any<PageRequest>())
        verify(salonRepository, never()).findAll(any<PageRequest>())
    }

    @Test
    fun `listSalons treats blank q as no filter`() {
        whenever(salonRepository.findAll(any<PageRequest>())).thenReturn(PageImpl(emptyList()))

        service.listSalons(0, 20, "   ")

        verify(salonRepository).findAll(any<PageRequest>())
        verify(salonRepository, never()).findAllByNameContainingIgnoreCase(any(), any<PageRequest>())
    }

    @Test
    fun `listSalons exposes deletionRequested flag from entity`() {
        val s1 = sampleSalon().apply { deletionRequestedAt = Instant.parse("2025-05-15T10:00:00Z") }
        whenever(salonRepository.findAll(any<PageRequest>())).thenReturn(PageImpl(listOf(s1)))
        whenever(salonMasterRepository.countsBySalonIds(any())).thenReturn(emptyList())

        val result = service.listSalons(0, 20, null)

        assertTrue(result.content[0].deletionRequested)
    }

    // ── getSalonDetail ─────────────────────────────────────────────────────────

    @Test
    fun `getSalonDetail returns full DTO with master rows`() {
        val salon = sampleSalon()
        val mid1 = UUID.fromString("00000000-0000-0000-0000-000000000201")
        val mid2 = UUID.fromString("00000000-0000-0000-0000-000000000202")
        val masters = listOf(
            sampleMaster(salon, mid1, "Anna", active = true),
            sampleMaster(salon, mid2, "Boris", active = false),
        )
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))
        whenever(salonMasterRepository.findAllBySalonId(salonId)).thenReturn(masters)

        val dto = service.getSalonDetail(salonId)

        assertEquals(salonId, dto.id)
        assertEquals("Test Salon", dto.name)
        assertEquals(2, dto.masterCount)
        assertEquals(1, dto.activeMasterCount)
        assertEquals(2, dto.masters.size)
        assertEquals("Anna", dto.masters[0].displayName)
        assertTrue(dto.masters[0].isActive)
        assertFalse(dto.masters[1].isActive)
    }

    @Test
    fun `getSalonDetail throws NotFound when salon missing`() {
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.empty())

        assertThrows<NotFoundException> { service.getSalonDetail(salonId) }
    }

    // ── forcePause ─────────────────────────────────────────────────────────────

    @Test
    fun `forcePause deactivates salon and writes audit log`() {
        val salon = sampleSalon(isActive = true)
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))

        service.forcePause(admin, salonId)

        assertFalse(salon.isActive)
        assertEquals(Instant.now(fixedClock), salon.updatedAt)
        verify(salonRepository).save(salon)
        verify(auditService).log("ADMIN_SALON_FORCE_PAUSED", adminId, "SALON", salonId.toString())
    }

    @Test
    fun `forcePause throws NotFound when salon missing`() {
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.empty())

        assertThrows<NotFoundException> { service.forcePause(admin, salonId) }
        verifyNoInteractions(auditService)
    }

    // ── forceUnpause ───────────────────────────────────────────────────────────

    @Test
    fun `forceUnpause activates salon and writes audit log`() {
        val salon = sampleSalon(isActive = false)
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))

        service.forceUnpause(admin, salonId)

        assertTrue(salon.isActive)
        verify(salonRepository).save(salon)
        verify(auditService).log("ADMIN_SALON_FORCE_UNPAUSED", adminId, "SALON", salonId.toString())
    }

    // ── forceDelete ────────────────────────────────────────────────────────────

    @Test
    fun `forceDelete redacts salon PII, deactivates masters, writes audit`() {
        val salon = sampleSalon().apply {
            logoUrl = "https://cdn/x.png"
            description = "Some description"
        }
        val mid1 = UUID.fromString("00000000-0000-0000-0000-000000000301")
        val mid2 = UUID.fromString("00000000-0000-0000-0000-000000000302")
        val masters = listOf(
            sampleMaster(salon, mid1, active = true),
            sampleMaster(salon, mid2, active = true),
        )
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))
        whenever(salonMasterRepository.findAllBySalonId(salonId)).thenReturn(masters)

        service.forceDelete(admin, salonId)

        assertEquals("Удалённый салон", salon.name)
        assertNull(salon.logoUrl)
        assertNull(salon.description)
        assertFalse(salon.isActive)
        assertEquals(Instant.now(fixedClock), salon.deletionFinalizedAt)
        masters.forEach { assertFalse(it.isActive) }
        verify(salonMasterRepository, times(2)).save(any<SalonMaster>())
        verify(auditService).log("ADMIN_SALON_FORCE_DELETED", adminId, "SALON", salonId.toString())
    }

    @Test
    fun `forceDelete on salon with no masters still redacts and audits`() {
        val salon = sampleSalon()
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon))
        whenever(salonMasterRepository.findAllBySalonId(salonId)).thenReturn(emptyList())

        service.forceDelete(admin, salonId)

        assertEquals("Удалённый салон", salon.name)
        verify(salonMasterRepository, never()).save(any<SalonMaster>())
        verify(auditService).log("ADMIN_SALON_FORCE_DELETED", adminId, "SALON", salonId.toString())
    }
}
