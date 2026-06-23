package com.qleex.finance.payroll

import com.qleex.bookings.MasterIncomeQueries
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.finance.payroll.dto.UpsertPayrollConfigDto
import com.qleex.finance.payroll.entity.PayrollStatement
import com.qleex.finance.payroll.entity.SalonMasterPayroll
import com.qleex.finance.payroll.enums.PayrollSchemeType
import com.qleex.finance.payroll.repository.PayrollStatementRepository
import com.qleex.finance.payroll.repository.SalonMasterPayrollRepository
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.Optional
import java.util.UUID

class PayrollServiceTest {

    private val salonRepository: SalonRepository = mock()
    private val salonMasterRepository: SalonMasterRepository = mock()
    private val payrollRepository: SalonMasterPayrollRepository = mock()
    private val statementRepository: PayrollStatementRepository = mock()
    private val incomeQueries: MasterIncomeQueries = mock()
    private val properties = PayrollProperties(enabled = true)
    private val service = PayrollService(
        salonRepository, salonMasterRepository, payrollRepository, statementRepository, incomeQueries, properties,
    )

    private val ownerUserId = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val salonId = UUID.fromString("00000000-0000-0000-0000-0000000000a2")
    private val salonMasterId = UUID.fromString("00000000-0000-0000-0000-0000000000a3")
    private val from = Instant.parse("2026-06-01T00:00:00Z")
    private val to = Instant.parse("2026-06-30T00:00:00Z")

    private val user: User = mock { on { id } doReturn ownerUserId }
    private val salon = Salon(name = "Test Salon", owner = mock()).also { setId(it, salonId) }
    private val salonMaster = SalonMaster(salon = salon, displayName = "Анна", sortOrder = 0).also { setId(it, salonMasterId) }

    @BeforeEach
    fun setUp() {
        whenever(salonRepository.findByOwnerId(ownerUserId)).thenReturn(salon)
        whenever(salonMasterRepository.findById(salonMasterId)).thenReturn(Optional.of(salonMaster))
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun stubSave() {
        whenever(statementRepository.saveAndFlush(any<PayrollStatement>())).thenAnswer {
            (it.arguments[0] as PayrollStatement).also { s -> setId(s, UUID.randomUUID()) }
        }
    }

    @Test
    fun `generateStatement, percent of revenue, earns the basis-point share`() {
        whenever(payrollRepository.findBySalonMasterId(salonMasterId))
            .thenReturn(SalonMasterPayroll(salonMasterId, salonId, PayrollSchemeType.PERCENT_OF_REVENUE, percentBps = 4_000))
        whenever(incomeQueries.incomeBySalonMaster(salonMasterId, from, to)).thenReturn(150_000)
        whenever(incomeQueries.completedCountBySalonMaster(salonMasterId, from, to)).thenReturn(2)
        stubSave()

        val s = service.generateStatement(user, salonMasterId, from, to)

        assertEquals(150_000, s.serviceRevenueKopecks)
        assertEquals(2, s.completedBookings)
        assertEquals(60_000, s.earnedKopecks) // 40% of 150000
        assertEquals(PayrollSchemeType.PERCENT_OF_REVENUE, s.schemeType)
        assertEquals(4_000, s.percentBps)
    }

    @Test
    fun `generateStatement, salary, earns the flat amount regardless of revenue`() {
        whenever(payrollRepository.findBySalonMasterId(salonMasterId))
            .thenReturn(SalonMasterPayroll(salonMasterId, salonId, PayrollSchemeType.SALARY, salaryKopecks = 80_000))
        whenever(incomeQueries.incomeBySalonMaster(salonMasterId, from, to)).thenReturn(150_000)
        whenever(incomeQueries.completedCountBySalonMaster(salonMasterId, from, to)).thenReturn(5)
        stubSave()

        val s = service.generateStatement(user, salonMasterId, from, to)

        assertEquals(150_000, s.serviceRevenueKopecks) // revenue still recorded
        assertEquals(80_000, s.earnedKopecks) // flat salary
    }

    @Test
    fun `a second statement for the same staff and period is rejected`() {
        whenever(payrollRepository.findBySalonMasterId(salonMasterId))
            .thenReturn(SalonMasterPayroll(salonMasterId, salonId, PayrollSchemeType.SALARY, salaryKopecks = 80_000))
        whenever(statementRepository.findBySalonMasterIdAndPeriodFromAndPeriodTo(salonMasterId, from, to))
            .thenReturn(PayrollStatement(salonId, salonMasterId, from, to, PayrollSchemeType.SALARY, null, 80_000, 0, 0, 80_000))

        assertThrows(BusinessRuleException::class.java) {
            service.generateStatement(user, salonMasterId, from, to)
        }
    }

    @Test
    fun `generateStatement without a scheme throws a business rule`() {
        whenever(payrollRepository.findBySalonMasterId(salonMasterId)).thenReturn(null)
        assertThrows(BusinessRuleException::class.java) {
            service.generateStatement(user, salonMasterId, from, to)
        }
    }

    @Test
    fun `upsertConfig rejects inconsistent scheme fields`() {
        whenever(payrollRepository.findBySalonMasterId(salonMasterId)).thenReturn(null)
        // percent without a rate
        assertThrows(BusinessRuleException::class.java) {
            service.upsertConfig(user, salonMasterId, UpsertPayrollConfigDto(PayrollSchemeType.PERCENT_OF_REVENUE))
        }
        // salary without an amount
        assertThrows(BusinessRuleException::class.java) {
            service.upsertConfig(user, salonMasterId, UpsertPayrollConfigDto(PayrollSchemeType.SALARY))
        }
        // percent carrying a salary
        assertThrows(BusinessRuleException::class.java) {
            service.upsertConfig(
                user, salonMasterId,
                UpsertPayrollConfigDto(PayrollSchemeType.PERCENT_OF_REVENUE, percentBps = 4_000, salaryKopecks = 1),
            )
        }
    }

    @Test
    fun `a staff member from another salon is not reachable (404)`() {
        val otherSalon = Salon(name = "Other", owner = mock()).also { setId(it, UUID.randomUUID()) }
        val foreignStaff = SalonMaster(salon = otherSalon, displayName = "Чужой", sortOrder = 0)
            .also { setId(it, salonMasterId) }
        whenever(salonMasterRepository.findById(salonMasterId)).thenReturn(Optional.of(foreignStaff))

        assertThrows(NotFoundException::class.java) {
            service.generateStatement(user, salonMasterId, from, to)
        }
    }

    @Test
    fun `everything 404s when the payroll feature is disabled`() {
        val disabled = PayrollService(
            salonRepository, salonMasterRepository, payrollRepository, statementRepository, incomeQueries,
            PayrollProperties(enabled = false),
        )
        assertThrows(NotFoundException::class.java) { disabled.listStaff(user) }
        assertThrows(NotFoundException::class.java) { disabled.generateStatement(user, salonMasterId, from, to) }
    }

    @Test
    fun `listStaff returns staff with their config attached`() {
        whenever(salonMasterRepository.findAllBySalonId(salonId)).thenReturn(listOf(salonMaster))
        whenever(payrollRepository.findAllBySalonId(salonId)).thenReturn(
            listOf(SalonMasterPayroll(salonMasterId, salonId, PayrollSchemeType.PERCENT_OF_REVENUE, percentBps = 3_000)),
        )

        val rows = service.listStaff(user)

        assertEquals(1, rows.size)
        assertEquals("Анна", rows[0].displayName)
        assertEquals(3_000, rows[0].config?.percentBps)
    }
}
