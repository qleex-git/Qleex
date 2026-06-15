package com.qleex.seo

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.data.domain.PageImpl
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class SitemapServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var salonRepository: SalonRepository

    private lateinit var service: SitemapService

    private val owner = testUser(role = Role.MASTER)

    @BeforeEach
    fun setUp() {
        service = SitemapService(masterProfileRepository, salonRepository, com.qleex.masters.MasterCatalogProperties())
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    @Test
    fun `masterEntries uses slug when present`() {
        val mid = UUID.fromString("00000000-0000-0000-0000-000000000201")
        val mp = MasterProfile(user = owner, displayName = "Anna", city = "Moscow").apply {
            slug = "anna-moscow"
            updatedAt = Instant.parse("2025-06-01T10:00:00Z")
            setId(this, mid)
        }
        whenever(masterProfileRepository.findAllByIsActiveTrueAndModerationStatus(any(), any())).thenReturn(PageImpl(listOf(mp)))

        val entries = service.masterEntries()

        assertEquals(1, entries.size)
        assertEquals("/masters/anna-moscow", entries[0].path)
        assertTrue(entries[0].updatedAt.contains("2025-06-01"))
    }

    @Test
    fun `masterEntries falls back to id when slug missing`() {
        val mid = UUID.fromString("00000000-0000-0000-0000-000000000202")
        val mp = MasterProfile(user = owner, displayName = "NoSlug", city = "Moscow").apply {
            slug = null
            setId(this, mid)
        }
        whenever(masterProfileRepository.findAllByIsActiveTrueAndModerationStatus(any(), any())).thenReturn(PageImpl(listOf(mp)))

        val entries = service.masterEntries()

        assertEquals("/masters/$mid", entries[0].path)
    }

    @Test
    fun `masterEntries returns empty when no active masters`() {
        whenever(masterProfileRepository.findAllByIsActiveTrueAndModerationStatus(any(), any())).thenReturn(PageImpl(emptyList()))

        assertTrue(service.masterEntries().isEmpty())
    }

    @Test
    fun `masterEntries includes NOT_SET masters when require-tax is false (offline era)`() {
        // Entity default taxStatus is NOT_SET; the default service has require-tax=false.
        val mp = MasterProfile(user = owner, displayName = "NoTax", city = "Moscow").apply {
            slug = "notax"
            setId(this, UUID.fromString("00000000-0000-0000-0000-000000000210"))
        }
        assertEquals(com.qleex.masters.enums.TaxStatus.NOT_SET, mp.taxStatus)
        whenever(masterProfileRepository.findAllByIsActiveTrueAndModerationStatus(any(), any())).thenReturn(PageImpl(listOf(mp)))

        assertEquals(1, service.masterEntries().size)
    }

    @Test
    fun `masterEntries excludes NOT_SET masters when require-tax is true`() {
        val taxed = MasterProfile(user = owner, displayName = "Taxed", city = "Moscow").apply {
            slug = "taxed"; taxStatus = com.qleex.masters.enums.TaxStatus.NPD
            setId(this, UUID.fromString("00000000-0000-0000-0000-000000000211"))
        }
        val notSet = MasterProfile(user = owner, displayName = "NotSet", city = "Moscow").apply {
            slug = "notset" // taxStatus defaults to NOT_SET
            setId(this, UUID.fromString("00000000-0000-0000-0000-000000000212"))
        }
        whenever(masterProfileRepository.findAllByIsActiveTrueAndModerationStatus(any(), any())).thenReturn(PageImpl(listOf(taxed, notSet)))
        val strict = SitemapService(
            masterProfileRepository, salonRepository,
            com.qleex.masters.MasterCatalogProperties(requireTaxDeclaration = true),
        )

        val entries = strict.masterEntries()

        assertEquals(1, entries.size)
        assertEquals("/masters/taxed", entries[0].path)
    }

    @Test
    fun `salonEntries returns path with salon id`() {
        val sid = UUID.fromString("00000000-0000-0000-0000-000000000301")
        val salon = Salon(name = "Studio", owner = owner).apply {
            updatedAt = Instant.parse("2025-06-02T10:00:00Z")
            setId(this, sid)
        }
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(salon)))

        val entries = service.salonEntries()

        assertEquals(1, entries.size)
        assertEquals("/salons/$sid", entries[0].path)
        assertTrue(entries[0].updatedAt.contains("2025-06-02"))
    }

    @Test
    fun `salonEntries returns empty when no active salons`() {
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(emptyList()))

        assertTrue(service.salonEntries().isEmpty())
    }
}
