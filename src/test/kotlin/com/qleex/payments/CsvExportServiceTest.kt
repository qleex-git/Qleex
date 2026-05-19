package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.payments.repository.CsvExportProjection
import com.qleex.payments.repository.PaymentRepository
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Duration
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class CsvExportServiceTest {

    @Mock lateinit var paymentRepository: PaymentRepository

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var auditService: AuditService

    private lateinit var csvExportService: CsvExportService

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val user = testUser(id = userId, role = Role.MASTER)
    private val fixedNow: Instant = Instant.parse("2026-05-19T12:00:00Z")
    private val fixedClock: java.time.Clock = java.time.Clock.fixed(fixedNow, java.time.ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        csvExportService = CsvExportService(
            paymentRepository,
            userRepository,
            auditService,
            tools.jackson.databind.json.JsonMapper.builder().build(),
            fixedClock,
        )
    }

    private fun projection(
        updatedAt: Instant = Instant.parse("2025-06-15T12:00:00Z"),
        serviceNames: String = "Стрижка",
        clientName: String? = "Анна Иванова",
        amountKopecks: Long = 300000L,
        platformFeeKopecks: Long = 30000L,
        masterPayoutKopecks: Long = 270000L,
    ) = object : CsvExportProjection {
        override fun getUpdatedAt() = updatedAt
        override fun getServiceNames() = serviceNames
        override fun getClientName() = clientName
        override fun getAmountKopecks() = amountKopecks
        override fun getPlatformFeeKopecks() = platformFeeKopecks
        override fun getMasterPayoutKopecks() = masterPayoutKopecks
    }

    @Test
    fun `buildCsv produces BOM header and correct data rows`() {
        val rows = listOf(
            projection(),
            projection(
                updatedAt = Instant.parse("2025-06-16T14:30:00Z"),
                serviceNames = "Маникюр",
                clientName = "Мария Петрова",
                amountKopecks = 200000L,
                platformFeeKopecks = 20000L,
                masterPayoutKopecks = 180000L,
            ),
        )

        val csv = csvExportService.buildCsv(rows, "Europe/Moscow").toString(Charsets.UTF_8)

        assertTrue(csv.startsWith("\uFEFF"))
        val lines = csv.lines().filter { it.isNotBlank() }
        assertEquals("Дата;Услуга;Клиент;Сумма (₽);Комиссия (₽);К выплате (₽)", lines[0].removePrefix("\uFEFF"))
        assertEquals("15.06.2025;Стрижка;Анна И.;3000;300;2700", lines[1])
        assertEquals("16.06.2025;Маникюр;Мария П.;2000;200;1800", lines[2])
    }

    @Test
    fun `buildCsv with empty period produces BOM and header only`() {
        val csv = csvExportService.buildCsv(emptyList(), "UTC").toString(Charsets.UTF_8)
        assertTrue(csv.startsWith("\uFEFF"))
        val lines = csv.lines().filter { it.isNotBlank() }
        assertEquals(1, lines.size)
    }

    @Test
    fun `buildCsv multi-service row has comma-separated names`() {
        val rows = listOf(projection(serviceNames = "Маникюр, Педикюр"))
        val csv = csvExportService.buildCsv(rows, "UTC").toString(Charsets.UTF_8)
        val lines = csv.lines().filter { it.isNotBlank() }
        assertTrue(lines[1].contains("Маникюр, Педикюр"))
    }

    // --- maskClientName ---

    @Test
    fun `maskClientName edge cases`() {
        assertEquals("Клиент", CsvExportService.maskClientName(null))
        assertEquals("Клиент", CsvExportService.maskClientName(""))
        assertEquals("Клиент", CsvExportService.maskClientName("   "))
        assertEquals("Анна", CsvExportService.maskClientName("Анна"))
        assertEquals("Анна И.", CsvExportService.maskClientName("Анна Иванова"))
        assertEquals("Анна П.", CsvExportService.maskClientName("  Анна  Петровна Сидорова  "))
    }

    // --- reserveExportSlot rate limit ---

    @Test
    fun `reserveExportSlot succeeds on first call`() {
        val freshUser = testUser(id = userId, role = Role.MASTER)
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(freshUser)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        assertDoesNotThrow { csvExportService.reserveExportSlot(user) }
        assertNotNull(freshUser.lastEarningsExportAt)
    }

    @Test
    fun `reserveExportSlot throws when called within 1 hour cooldown`() {
        val freshUser = testUser(id = userId, role = Role.MASTER)
        freshUser.lastEarningsExportAt = fixedNow.minus(Duration.ofMinutes(30))
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(freshUser)

        val ex = assertThrows(BusinessRuleException::class.java) {
            csvExportService.reserveExportSlot(user)
        }
        assertEquals(ErrorCode.EARNINGS_EXPORT_RATE_LIMITED, ex.errorCode)
        assertNotNull(ex.details?.get("nextAvailableAt"))
    }
}
