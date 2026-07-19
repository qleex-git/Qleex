package com.qleex.clientnotes

import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.MasterProfileService
import com.qleex.masters.entity.MasterProfile
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.*

@ExtendWith(MockitoExtension::class)
class ClientExportServiceTest {

    @Mock lateinit var clientCrmAssembler: ClientCrmAssembler

    @Mock lateinit var masterProfileService: MasterProfileService

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Mock lateinit var redisTemplate: StringRedisTemplate

    @Mock lateinit var valueOps: ValueOperations<String, String>

    @Mock lateinit var auditService: com.qleex.audit.AuditService
    @Mock lateinit var clientVisitExportRepository: ClientVisitExportRepository
    private val objectMapper = tools.jackson.databind.json.JsonMapper.builder().build()

    private lateinit var service: ClientExportService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val clientId1 = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val clientId2 = UUID.fromString("00000000-0000-0000-0000-000000000003")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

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

    @BeforeEach
    fun setUp() {
        service = ClientExportService(
            clientCrmAssembler, masterProfileService,
            userAuthIdentityRepository, redisTemplate, auditService, objectMapper,
            clientVisitExportRepository,
        )
    }

    @Test
    fun `export csvFormat`() {
        val master = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(clientCrmAssembler.exportClientList(masterId, ClientExportService.MAX_ROWS)).thenReturn(
            listOf(
                ClientExportRow(
                    clientId = clientId1, clientName = "Anna", tags = listOf("VIP"),
                    segment = ClientSegment.LOYAL, totalVisits = 10,
                    lastVisitAt = Instant.parse("2025-06-01T10:00:00Z"), birthday = LocalDate.of(1990, 3, 15),
                    internalRating = 5, note = "Regular client",
                )
            )
        )
        whenever(userAuthIdentityRepository.findAllByUserIdIn(listOf(clientId1))).thenReturn(emptyList())

        val csv = String(service.export(masterUser), Charsets.UTF_8)

        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("Имя;Телефон;Email;Теги;Сегмент;Визитов;Последний визит;ДР;Рейтинг;Заметка"))
        assertTrue(csv.contains("Anna"))
        assertTrue(csv.contains("VIP"))
        assertTrue(csv.contains("LOYAL"))
        assertTrue(csv.contains("10"))
        assertTrue(csv.contains("01.06.2025"))
        assertTrue(csv.contains("15.03.1990"))
        assertTrue(csv.contains("Regular client"))
    }

    @Test
    fun `export maskedContacts`() {
        val master = testMasterProfile()
        val client = testUser(id = clientId1, role = Role.CLIENT)
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(clientCrmAssembler.exportClientList(masterId, ClientExportService.MAX_ROWS)).thenReturn(
            listOf(
                ClientExportRow(
                    clientId = clientId1, clientName = "Test", tags = emptyList(),
                    segment = ClientSegment.NEW, totalVisits = 1, lastVisitAt = null,
                    birthday = null, internalRating = null, note = null,
                )
            )
        )

        val phoneIdentity = UserAuthIdentity(user = client, provider = AuthProvider.PHONE, providerUserId = "+79001234567")
        val emailIdentity = UserAuthIdentity(user = client, provider = AuthProvider.EMAIL, providerUserId = "anna@example.com")
        whenever(userAuthIdentityRepository.findAllByUserIdIn(listOf(clientId1))).thenReturn(listOf(phoneIdentity, emailIdentity))

        val csv = String(service.export(masterUser), Charsets.UTF_8)

        // Phone: +7*** (masked)
        assertTrue(csv.contains("+7***"))
        // Email: a***@example.com (masked)
        assertTrue(csv.contains("a***@example.com"))
    }

    @Test
    fun `exportFull returns UNMASKED contacts (no-lock-in) and audits the bulk export`() {
        val master = testMasterProfile()
        val client = testUser(id = clientId1, role = Role.CLIENT)
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(clientCrmAssembler.exportClientList(masterId, ClientExportService.MAX_ROWS_FULL)).thenReturn(
            listOf(
                ClientExportRow(
                    clientId = clientId1, clientName = "Test", tags = emptyList(),
                    segment = ClientSegment.NEW, totalVisits = 1, lastVisitAt = null,
                    birthday = null, internalRating = null, note = null,
                ),
            ),
        )
        whenever(userAuthIdentityRepository.findAllByUserIdIn(listOf(clientId1))).thenReturn(
            listOf(UserAuthIdentity(user = client, provider = AuthProvider.PHONE, providerUserId = "+79001234567")),
        )

        val csv = String(service.exportFull(masterUser), Charsets.UTF_8)

        assertTrue(csv.contains("+79001234567"), "full export must be UNMASKED (not +7***)")
        verify(auditService).log(
            eq("CLIENT_BASE_EXPORTED_FULL"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `export rateLimit`() {
        val master = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(false)

        assertThrows<BusinessRuleException> {
            service.export(masterUser)
        }
    }

    @Test
    fun `export emptyClients`() {
        val master = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(clientCrmAssembler.exportClientList(masterId, ClientExportService.MAX_ROWS)).thenReturn(emptyList())

        val csv = String(service.export(masterUser), Charsets.UTF_8)

        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("Имя;Телефон;Email;Теги;Сегмент;Визитов;Последний визит;ДР;Рейтинг;Заметка"))
        // Only header, no data rows
        val lines = csv.trim().lines()
        assertEquals(1, lines.size)
    }

    @Test
    fun `export enforces MAX_ROWS cap`() {
        val master = testMasterProfile()
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(master)
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(clientCrmAssembler.exportClientList(masterId, ClientExportService.MAX_ROWS)).thenReturn(emptyList())

        service.export(masterUser)

        verify(clientCrmAssembler).exportClientList(masterId, ClientExportService.MAX_ROWS)
    }

    /**
     * Phase 4 — "no lock-in" in a form a master can actually reuse: a workbook has no encoding or
     * delimiter to get wrong, and it carries the VISIT HISTORY, which a single flat CSV cannot.
     */
    @Test
    fun `xlsx export carries both the client sheet and the visit history`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(testMasterProfile())
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(clientCrmAssembler.exportClientList(eq(masterId), any())).thenReturn(
            listOf(
                ClientExportRow(
                    clientId = clientId1, clientName = "Ольга", tags = listOf("VIP"),
                    segment = ClientSegment.LOYAL, totalVisits = 2,
                    lastVisitAt = Instant.parse("2026-03-15T00:00:00Z"),
                    birthday = LocalDate.of(1990, 7, 4), internalRating = 5, note = "любит чай",
                ),
            ),
        )
        whenever(userAuthIdentityRepository.findAllByUserIdIn(any())).thenReturn(emptyList())
        whenever(clientVisitExportRepository.findVisitsForExport(eq(masterId), any())).thenReturn(
            listOf(
                arrayOf<Any>(clientId1, Instant.parse("2026-03-15T00:00:00Z").toEpochMilli(), "Стрижка", 250_000L),
                arrayOf<Any>(clientId1, Instant.parse("2026-04-20T00:00:00Z").toEpochMilli(), "Окрашивание", 700_000L),
            ),
        )

        val bytes = service.exportFullXlsx(masterUser)

        org.apache.poi.xssf.usermodel.XSSFWorkbook(java.io.ByteArrayInputStream(bytes)).use { wb ->
            assertEquals(listOf("Клиенты", "Визиты"), (0 until wb.numberOfSheets).map { wb.getSheetAt(it).sheetName })

            val clients = wb.getSheet("Клиенты")
            assertEquals("Имя", clients.getRow(0).getCell(0).stringCellValue)
            assertEquals("Ольга", clients.getRow(1).getCell(0).stringCellValue)

            val visits = wb.getSheet("Визиты")
            assertEquals(listOf("Клиент", "Дата", "Услуга", "Сумма"), (0..3).map { visits.getRow(0).getCell(it).stringCellValue })
            assertEquals("Ольга", visits.getRow(1).getCell(0).stringCellValue)
            assertEquals("Стрижка", visits.getRow(1).getCell(2).stringCellValue)
            // Money is stored in kopecks and exported in rubles, like the rest of the API.
            assertEquals("2500", visits.getRow(1).getCell(3).stringCellValue)
        }
    }

    @Test
    fun `xlsx export shares the full-export hourly bucket with the CSV variant`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(testMasterProfile())
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(eq("client-export-full:$masterId"), any(), any<Duration>())).thenReturn(false)

        // Choosing a different FORMAT is a presentation choice, not a second entitlement to bulk-export
        // everyone's contacts.
        assertThrows<BusinessRuleException> { service.exportFullXlsx(masterUser) }
    }

    /**
     * Regression: the formula guard fired on a leading `+`, so every exported phone became `'+7…` —
     * neither a working phone nor something our own importer can read back.
     */
    @Test
    fun `xlsx export does not mangle phone numbers with the formula guard`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(testMasterProfile())
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true)
        whenever(clientCrmAssembler.exportClientList(eq(masterId), any())).thenReturn(
            listOf(
                ClientExportRow(
                    clientId = clientId1, clientName = "=SUM(A1)", tags = emptyList(), segment = null,
                    totalVisits = 0, lastVisitAt = null, birthday = null, internalRating = null, note = null,
                ),
            ),
        )
        val identity = com.qleex.users.entity.UserAuthIdentity(
            user = testUser(id = clientId1, role = com.qleex.users.enums.Role.CLIENT),
            provider = AuthProvider.PHONE,
            providerUserId = "+79001112233",
        )
        whenever(userAuthIdentityRepository.findAllByUserIdIn(any())).thenReturn(listOf(identity))
        whenever(clientVisitExportRepository.findVisitsForExport(eq(masterId), any())).thenReturn(emptyList())

        val bytes = service.exportFullXlsx(masterUser)

        org.apache.poi.xssf.usermodel.XSSFWorkbook(java.io.ByteArrayInputStream(bytes)).use { wb ->
            val row = wb.getSheet("Клиенты").getRow(1)
            assertEquals("+79001112233", row.getCell(1).stringCellValue) // untouched
            assertEquals("\'=SUM(A1)", row.getCell(0).stringCellValue) // still neutralised
        }
    }
}
