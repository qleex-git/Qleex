package com.qleex.bookings

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.ServiceVariantRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.lenient
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.*

@ExtendWith(MockitoExtension::class)
class ServiceBundleResolverTest {

    @Mock
    lateinit var masterServiceRepository: MasterServiceRepository

    @Mock
    lateinit var serviceVariantRepository: ServiceVariantRepository

    private lateinit var resolver: ServiceBundleResolver

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId1 = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val serviceId2 = UUID.fromString("00000000-0000-0000-0000-000000000021")
    private val serviceId3 = UUID.fromString("00000000-0000-0000-0000-000000000022")

    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun testService(id: UUID, name: String, priceKopecks: Long, durationMinutes: Int): MasterService {
        val master = testMasterProfile()
        val ms = MasterService(master = master, name = name, priceKopecks = priceKopecks, durationMinutes = durationMinutes)
        setId(ms, id)
        return ms
    }

    @BeforeEach
    fun setUp() {
        resolver = ServiceBundleResolver(masterServiceRepository, serviceVariantRepository)
        // Default: services have no variants
        lenient().whenever(serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(any()))
            .thenReturn(emptyList())
    }

    @Test
    fun `resolve single service returns bundle with 1 service`() {
        val svc = testService(serviceId1, "Haircut", 200000, 60)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId1, masterId)).thenReturn(svc)

        val bundle = resolver.resolve(serviceId1, null, masterId)

        assertEquals(1, bundle.services.size)
        assertEquals(3600L, bundle.totalDurationSeconds)
        assertEquals(200000, bundle.totalPriceKopecks)
        assertEquals(1, bundle.resolvedItems.size)
        assertNull(bundle.resolvedItems[0].variant)
    }

    @Test
    fun `resolve with additionals returns correct order and totals`() {
        val svc1 = testService(serviceId1, "Haircut", 200000, 60)
        val svc2 = testService(serviceId2, "Coloring", 500000, 120)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId1, masterId)).thenReturn(svc1)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId2, masterId)).thenReturn(svc2)

        val bundle = resolver.resolve(serviceId1, listOf(serviceId2), masterId)

        assertEquals(2, bundle.services.size)
        assertEquals(serviceId1, bundle.services[0].id)
        assertEquals(serviceId2, bundle.services[1].id)
        assertEquals(180 * 60L, bundle.totalDurationSeconds) // 60 + 120
        assertEquals(700000, bundle.totalPriceKopecks) // 200000 + 500000
    }

    @Test
    fun `resolve rejects more than 5 services`() {
        val svc1 = testService(serviceId1, "Haircut", 200000, 60)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId1, masterId)).thenReturn(svc1)

        val additionalIds = (1..5).map { UUID.randomUUID() }

        val ex = assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(serviceId1, additionalIds, masterId)
        }
        assertTrue(ex.message!!.contains("Максимум"))
    }

    @Test
    fun `resolve rejects duplicates`() {
        val svc1 = testService(serviceId1, "Haircut", 200000, 60)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId1, masterId)).thenReturn(svc1)

        val ex = assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(serviceId1, listOf(serviceId1), masterId)
        }
        assertTrue(ex.message!!.contains("Дублирующ"))
    }

    @Test
    fun `resolve rejects inactive service`() {
        val svc1 = testService(serviceId1, "Haircut", 200000, 60)
        val svc2 = testService(serviceId2, "Coloring", 500000, 120).apply { isActive = false }
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId1, masterId)).thenReturn(svc1)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId2, masterId)).thenReturn(svc2)

        assertThrows(BusinessRuleException::class.java) {
            resolver.resolve(serviceId1, listOf(serviceId2), masterId)
        }
    }

    @Test
    fun `resolveForSlots validates same rules`() {
        val svc1 = testService(serviceId1, "Haircut", 200000, 60)
        val svc2 = testService(serviceId2, "Coloring", 500000, 120)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId1, masterId)).thenReturn(svc1)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId2, masterId)).thenReturn(svc2)

        val bundle = resolver.resolveForSlots(listOf(serviceId1, serviceId2), masterId)

        assertEquals(2, bundle.services.size)
        assertEquals(180 * 60L, bundle.totalDurationSeconds)
        assertEquals(700000, bundle.totalPriceKopecks)
    }

    @Test
    fun `resolveForSlots rejects empty list`() {
        assertThrows(BusinessRuleException::class.java) {
            resolver.resolveForSlots(emptyList(), masterId)
        }
    }

    @Test
    fun `resolveForSlots rejects duplicate serviceIds`() {
        assertThrows(BusinessRuleException::class.java) {
            resolver.resolveForSlots(listOf(serviceId1, serviceId1), masterId)
        }
    }

    @Test
    fun `resolve rejects service not found for master`() {
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId1, masterId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            resolver.resolve(serviceId1, null, masterId)
        }
    }
}
