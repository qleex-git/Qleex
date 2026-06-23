package com.qleex.integration

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.finance.payroll.PayrollService
import com.qleex.finance.payroll.dto.UpsertPayrollConfigDto
import com.qleex.finance.payroll.enums.PayrollSchemeType
import com.qleex.common.exception.NotFoundException
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * #11 финмодуль — Фаза 4: payroll must attribute revenue to the actual performer (`salon_master_id`),
 * not the salon owner (`master_id`), compute the scheme on real Postgres, and stay owner-scoped.
 */
@TestPropertySource(properties = ["app.finance.payroll.enabled=true"])
class PayrollIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var payrollService: PayrollService

    @Autowired lateinit var bookingRepository: BookingRepository

    @Autowired lateinit var salonRepository: SalonRepository

    @Autowired lateinit var salonMasterRepository: SalonMasterRepository

    @Test
    fun `statement attributes per-staff revenue and applies the commission`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()
        val now = Instant.now()
        val from = now.minus(5, ChronoUnit.DAYS)
        val to = now.plus(1, ChronoUnit.DAYS)

        val salon = salonRepository.save(Salon(name = "Студия", owner = setup.masterUser))
        val staff = salonMasterRepository.save(SalonMaster(salon = salon, displayName = "Анна", sortOrder = 0))

        // A completed booking performed by `staff` worth 1500 ₽ (salon_master_id set; master = owner).
        bookingRepository.saveAndFlush(
            Booking(
                client = setup.clientUser,
                master = master,
                service = service,
                startsAt = now.minus(2, ChronoUnit.DAYS),
                endsAt = now.minus(2, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                status = BookingStatus.COMPLETED,
                servicePriceSnapshotKopecks = 150_000,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ).apply {
                completedAt = now.minus(2, ChronoUnit.DAYS)
                salonMaster = staff
            },
        )

        payrollService.upsertConfig(
            setup.masterUser, staff.id!!,
            UpsertPayrollConfigDto(PayrollSchemeType.PERCENT_OF_REVENUE, percentBps = 4_000),
        )

        val stmt = payrollService.generateStatement(setup.masterUser, staff.id!!, from, to)

        assertEquals(150_000, stmt.serviceRevenueKopecks)
        assertEquals(1, stmt.completedBookings)
        assertEquals(60_000, stmt.earnedKopecks) // 40% of 1500 ₽
        assertEquals(1, payrollService.listStatements(setup.masterUser, staff.id!!).size)

        // A second statement for the same staff + period is blocked (no duplicate payout history).
        assertThrows(com.qleex.common.exception.BusinessRuleException::class.java) {
            payrollService.generateStatement(setup.masterUser, staff.id!!, from, to)
        }
        assertEquals(1, payrollService.listStatements(setup.masterUser, staff.id!!).size)
    }

    @Test
    fun `a non-owner cannot generate a statement for the salon's staff`() {
        val setup = setupMasterWithSchedule()
        val salon = salonRepository.save(Salon(name = "Студия", owner = setup.masterUser))
        val staff = salonMasterRepository.save(SalonMaster(salon = salon, displayName = "Анна", sortOrder = 0))
        val now = Instant.now()

        // setup.clientUser owns no salon → findByOwnerId returns null → 404.
        assertThrows(NotFoundException::class.java) {
            payrollService.generateStatement(setup.clientUser, staff.id!!, now.minus(5, ChronoUnit.DAYS), now)
        }
    }
}
