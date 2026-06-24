package com.qleex.content

import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.Optional
import java.util.UUID

class ContentStudioServiceTest {

    private val masterProfileRepository: MasterProfileRepository = mock()
    private val masterServiceRepository: MasterServiceRepository = mock()
    private val port = TemplateContentProvider() // real deterministic provider

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val otherMasterId = UUID.fromString("00000000-0000-0000-0000-000000000099")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private lateinit var master: MasterProfile
    private lateinit var service: ContentStudioService

    @BeforeEach
    fun setUp() {
        master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId).apply {
            displayName = "Анна"
            city = "Москва"
            slug = "anna-nails"
        }
        service = ContentStudioService(masterProfileRepository, masterServiceRepository, port)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
    }

    private fun ownService() = MasterTestFixtures.masterService(master = master, id = serviceId).apply {
        name = "Маникюр"; priceKopecks = 150_000
    }

    @Test
    fun `builds variants mentioning the own service plus the booking path and provider`() {
        whenever(masterServiceRepository.findById(serviceId)).thenReturn(Optional.of(ownService()))

        val result = service.generate(masterUser, GenerateContentRequestDto(serviceId = serviceId))

        assertEquals(ContentStyle.entries.size, result.variants.size)
        assertTrue(result.variants.any { it.text.contains("Маникюр") && it.text.contains("1500") })
        assertEquals("/m/anna-nails", result.bookingPath)
        assertEquals("template", result.provider)
    }

    @Test
    fun `a serviceId belonging to another master degrades to a generic post (no leak)`() {
        val otherMaster = MasterTestFixtures.masterProfile(
            user = testUser(id = UUID.randomUUID(), role = Role.MASTER), timezone = "Europe/Moscow", id = otherMasterId,
        )
        val foreign: MasterService = MasterTestFixtures.masterService(master = otherMaster, id = serviceId).apply {
            name = "Секретная услуга"; priceKopecks = 999_900
        }
        whenever(masterServiceRepository.findById(serviceId)).thenReturn(Optional.of(foreign))

        val result = service.generate(masterUser, GenerateContentRequestDto(serviceId = serviceId))

        assertFalse(result.variants.any { it.text.contains("Секретная услуга") }) // never leaks another master's service
        assertEquals("/m/anna-nails", result.bookingPath)
    }

    @Test
    fun `a soft-deleted own service degrades to a generic post (no stale price-title leak)`() {
        val deleted = ownService().apply { isActive = false }
        whenever(masterServiceRepository.findById(serviceId)).thenReturn(Optional.of(deleted))

        val result = service.generate(masterUser, GenerateContentRequestDto(serviceId = serviceId))

        assertFalse(result.variants.any { it.text.contains("Маникюр") }) // removed service is not advertised
        assertFalse(result.variants.any { it.text.contains("1500") }) // nor its stale price
    }

    @Test
    fun `no serviceId yields a generic caption`() {
        val result = service.generate(masterUser, GenerateContentRequestDto())

        assertEquals(ContentStyle.entries.size, result.variants.size)
        result.variants.forEach { assertTrue(it.text.contains("{link}")) }
    }

    @Test
    fun `bookingPath is null when the master has no slug yet`() {
        master.slug = null
        val result = service.generate(masterUser, GenerateContentRequestDto())
        assertNull(result.bookingPath)
    }
}
