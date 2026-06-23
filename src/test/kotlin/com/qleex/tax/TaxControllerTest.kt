package com.qleex.tax

import com.qleex.common.exception.NotFoundException
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.LocalDate
import java.util.UUID

class TaxControllerTest {

    private val service: TaxReserveService = mock()
    private val user = testUser(id = UUID.randomUUID(), role = Role.MASTER)
    private val sampleDto = TaxReserveDto(
        npdEnabled = true, currentMonthIncomeRubles = 1000, currentMonthReserveRubles = 30,
        effectiveRatePercent = 3, ytdIncomeRubles = 1000, annualCeilingRubles = 2_400_000,
        ceilingUsedPercent = 0, overCeiling = false, deductionRemainingRubles = 9990,
        nextPaymentDeadline = LocalDate.of(2026, 7, 28),
    )

    @Test
    fun `404s every endpoint while the feature is off (hard kill-switch)`() {
        val controller = TaxController(service, TaxProperties(enabled = false))
        assertThrows(NotFoundException::class.java) { controller.getReserve(user) }
        assertThrows(NotFoundException::class.java) { controller.updateSettings(user, UpdateTaxSettingsDto(npdEnabled = true)) }
    }

    @Test
    fun `delegates to the service when enabled`() {
        val controller = TaxController(service, TaxProperties(enabled = true))
        whenever(service.getReserve(user)).thenReturn(sampleDto)

        val resp = controller.getReserve(user)

        assertEquals(sampleDto, resp.body!!.data)
        verify(service).getReserve(user)
    }
}
