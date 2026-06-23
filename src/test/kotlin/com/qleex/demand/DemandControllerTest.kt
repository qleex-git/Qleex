package com.qleex.demand

import com.qleex.common.exception.NotFoundException
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

class DemandControllerTest {

    private val demandService: DemandService = mock()
    private val user = testUser(id = UUID.randomUUID(), role = Role.MASTER)
    private val sample = DemandHeatmapDto(windowDays = 90, totalBookings = 0, cells = emptyList(), busiest = emptyList(), peakDayOfWeek = null)

    @Test
    fun `404s while the feature is off (hard kill-switch)`() {
        val controller = DemandController(demandService, DemandProperties(enabled = false))
        assertThrows(NotFoundException::class.java) { controller.heatmap(user, 90) }
    }

    @Test
    fun `delegates to the service when enabled`() {
        val controller = DemandController(demandService, DemandProperties(enabled = true))
        whenever(demandService.getHeatmap(user, 90)).thenReturn(sample)

        val resp = controller.heatmap(user, 90)

        assertEquals(sample, resp.body!!.data)
        verify(demandService).getHeatmap(user, 90)
    }
}
