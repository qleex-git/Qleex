package com.qleex.admin

import com.qleex.audit.AdminAuditService
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.ServiceCategory
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Pageable
import java.util.*

class ServiceCategoryAdminServiceTest {

    private val masterServiceRepository: MasterServiceRepository = mock()
    private val adminAuditService: AdminAuditService = mock()
    private val service = ServiceCategoryAdminService(masterServiceRepository, adminAuditService)

    private val actor = testUser(role = Role.ADMIN)
    private val request: HttpServletRequest = mock {
        on { method } doReturn "PATCH"
        on { requestURI } doReturn "/api/v1/admin/services/test/category"
        on { getHeader("User-Agent") } doReturn "TestAgent"
    }

    private fun createMasterProfile(id: UUID = UUID.randomUUID()): MasterProfile {
        val master = MasterProfile(user = testUser(role = Role.MASTER), displayName = "Мастер Анна", city = "Moscow")
        val idField = MasterProfile::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(master, id)
        return master
    }

    private fun createMasterService(
        id: UUID = UUID.randomUUID(),
        master: MasterProfile = createMasterProfile(),
        category: ServiceCategory? = null,
    ): MasterService {
        val svc = MasterService(master = master, name = "Стрижка", priceKopecks = 200000, durationMinutes = 60, category = category)
        val idField = MasterService::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(svc, id)
        return svc
    }

    // --- listUncategorized ---

    @Test
    fun `listUncategorized returns paginated report with metadata`() {
        val svc = createMasterService()
        val page = PageImpl(listOf(svc), PageRequest.of(0, 50), 1)
        whenever(masterServiceRepository.findUncategorizedActive(any<Pageable>())).thenReturn(page)
        whenever(masterServiceRepository.countUncategorizedActive()).thenReturn(1L)

        val result = service.listUncategorized(0, 50)

        assertEquals(1L, result.totalUncategorized)
        assertEquals(0, result.page)
        assertEquals(50, result.size)
        assertEquals(1, result.totalPages)
        assertEquals(1, result.services.size)
        assertEquals(svc.name, result.services[0].serviceName)
    }

    @Test
    fun `listUncategorized caps size at 100`() {
        whenever(masterServiceRepository.findUncategorizedActive(any<Pageable>())).thenReturn(PageImpl(emptyList()))
        whenever(masterServiceRepository.countUncategorizedActive()).thenReturn(0L)

        val result = service.listUncategorized(0, 500)

        assertEquals(100, result.size)
        verify(masterServiceRepository).findUncategorizedActive(argThat<Pageable> { pageSize == 100 })
    }

    // --- setCategory ---

    @Test
    fun `setCategory on null category sets and returns old=null new=HAIR`() {
        val svc = createMasterService(category = null)
        whenever(masterServiceRepository.findById(svc.id!!)).thenReturn(Optional.of(svc))
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        val result = service.setCategory(svc.id!!, ServiceCategory.HAIRCUTS, actor, request)

        assertNull(result.oldCategory)
        assertEquals(ServiceCategory.HAIRCUTS, result.newCategory)
        assertEquals(ServiceCategory.HAIRCUTS, svc.category)
    }

    @Test
    fun `setCategory overwrites existing category`() {
        val svc = createMasterService(category = ServiceCategory.HAIRCUTS)
        whenever(masterServiceRepository.findById(svc.id!!)).thenReturn(Optional.of(svc))
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        val result = service.setCategory(svc.id!!, ServiceCategory.MANICURE, actor, request)

        assertEquals(ServiceCategory.HAIRCUTS, result.oldCategory)
        assertEquals(ServiceCategory.MANICURE, result.newCategory)
    }

    @Test
    fun `setCategory unknown service throws NotFoundException`() {
        val unknownId = UUID.randomUUID()
        whenever(masterServiceRepository.findById(unknownId)).thenReturn(Optional.empty())

        assertThrows<NotFoundException> {
            service.setCategory(unknownId, ServiceCategory.HAIRCUTS, actor, request)
        }
    }

    @Test
    fun `setCategory audits with rich details`() {
        val master = createMasterProfile()
        val svc = createMasterService(master = master, category = ServiceCategory.HAIRCUTS)
        whenever(masterServiceRepository.findById(svc.id!!)).thenReturn(Optional.of(svc))
        whenever(masterServiceRepository.save(any<MasterService>())).thenAnswer { it.arguments[0] }

        service.setCategory(svc.id!!, ServiceCategory.MANICURE, actor, request)

        verify(adminAuditService).logWriteActionWithDetails(
            action = eq("SET_SERVICE_CATEGORY"),
            actor = eq(actor),
            request = eq(request),
            entityType = eq("MASTER_SERVICE"),
            entityId = eq(svc.id.toString()),
            details = argThat {
                this["oldCategory"] == "HAIRCUTS" &&
                    this["newCategory"] == "MANICURE" &&
                    this["isOverwrite"] == true &&
                    this["serviceName"] == "Стрижка" &&
                    this["masterId"] == master.id.toString() &&
                    this["masterDisplayName"] == "Мастер Анна"
            },
        )
    }

    // --- bulkSetCategory ---

    @Test
    fun `bulkSetCategory dedupes IDs`() {
        val id = UUID.randomUUID()
        val svc = createMasterService(id = id)
        whenever(masterServiceRepository.findAllById(listOf(id))).thenReturn(listOf(svc))
        whenever(masterServiceRepository.saveAll(any<List<MasterService>>())).thenAnswer { it.arguments[0] }

        val result = service.bulkSetCategory(listOf(id, id, id), ServiceCategory.HAIRCUTS, true, actor, request)

        assertEquals(1, result.requestedCount)
        verify(masterServiceRepository).findAllById(listOf(id))
    }

    @Test
    fun `bulkSetCategory with onlyIfNull=true skips already-categorized`() {
        val svc1 = createMasterService(category = null)
        val svc2 = createMasterService(category = ServiceCategory.HAIRCUTS)
        whenever(masterServiceRepository.findAllById(any<List<UUID>>())).thenReturn(listOf(svc1, svc2))
        whenever(masterServiceRepository.saveAll(any<List<MasterService>>())).thenAnswer { it.arguments[0] }

        val result = service.bulkSetCategory(
            listOf(svc1.id!!, svc2.id!!), ServiceCategory.MANICURE, onlyIfNull = true, actor, request,
        )

        assertEquals(2, result.requestedCount)
        assertEquals(2, result.matchedCount)
        assertEquals(1, result.updatedCount)
        assertEquals(ServiceCategory.MANICURE, svc1.category)
        assertEquals(ServiceCategory.HAIRCUTS, svc2.category) // not overwritten
    }

    @Test
    fun `bulkSetCategory with onlyIfNull=false overwrites all`() {
        val svc1 = createMasterService(category = null)
        val svc2 = createMasterService(category = ServiceCategory.HAIRCUTS)
        whenever(masterServiceRepository.findAllById(any<List<UUID>>())).thenReturn(listOf(svc1, svc2))
        whenever(masterServiceRepository.saveAll(any<List<MasterService>>())).thenAnswer { it.arguments[0] }

        val result = service.bulkSetCategory(
            listOf(svc1.id!!, svc2.id!!), ServiceCategory.MANICURE, onlyIfNull = false, actor, request,
        )

        assertEquals(2, result.updatedCount)
        assertEquals(ServiceCategory.MANICURE, svc1.category)
        assertEquals(ServiceCategory.MANICURE, svc2.category)
    }

    @Test
    fun `bulkSetCategory returns correct counts`() {
        val svc = createMasterService()
        whenever(masterServiceRepository.findAllById(any<List<UUID>>())).thenReturn(listOf(svc))
        whenever(masterServiceRepository.saveAll(any<List<MasterService>>())).thenAnswer { it.arguments[0] }

        val result = service.bulkSetCategory(
            listOf(svc.id!!, UUID.randomUUID()), ServiceCategory.HAIRCUTS, true, actor, request,
        )

        assertEquals(2, result.requestedCount)
        assertEquals(1, result.matchedCount)
        assertEquals(1, result.updatedCount)
    }

    @Test
    fun `bulkSetCategory with some unknown IDs - matchedCount less than requestedCount`() {
        val unknownId = UUID.randomUUID()
        whenever(masterServiceRepository.findAllById(any<List<UUID>>())).thenReturn(emptyList())
        whenever(masterServiceRepository.saveAll(any<List<MasterService>>())).thenAnswer { it.arguments[0] }

        val result = service.bulkSetCategory(listOf(unknownId), ServiceCategory.HAIRCUTS, true, actor, request)

        assertEquals(1, result.requestedCount)
        assertEquals(0, result.matchedCount)
        assertEquals(0, result.updatedCount)
    }

    @Test
    fun `bulkSetCategory audits with counts and category`() {
        val svc = createMasterService()
        whenever(masterServiceRepository.findAllById(any<List<UUID>>())).thenReturn(listOf(svc))
        whenever(masterServiceRepository.saveAll(any<List<MasterService>>())).thenAnswer { it.arguments[0] }

        service.bulkSetCategory(listOf(svc.id!!), ServiceCategory.HAIRCUTS, true, actor, request)

        verify(adminAuditService).logWriteActionWithDetails(
            action = eq("BULK_SET_SERVICE_CATEGORY"),
            actor = eq(actor),
            request = eq(request),
            entityType = eq("MASTER_SERVICE"),
            entityId = eq("bulk"),
            details = argThat {
                this["category"] == "HAIRCUTS" &&
                    this["requestedCount"] == 1 &&
                    this["matchedCount"] == 1 &&
                    this["updatedCount"] == 1 &&
                    this["onlyIfNull"] == true
            },
        )
    }
}
