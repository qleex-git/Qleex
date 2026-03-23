package com.qleex.analytics

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate
import java.time.ZoneOffset

class QueryGuardrailsTest {

    private val props = QueryGuardrailProperties(maxRangeDays = 90, defaultRangeDays = 30, slowThresholdMs = 3000)

    @Test
    fun `validated passes for period within range`() {
        val period = AnalyticsPeriod(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 3, 1))
        assertDoesNotThrow { period.validated(props) }
    }

    @Test
    fun `validated throws for period exceeding max range`() {
        val period = AnalyticsPeriod(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31))
        val ex = assertThrows<IllegalArgumentException> { period.validated(props) }
        assertTrue(ex.message!!.contains("exceeds maximum allowed range"))
    }

    @Test
    fun `validated passes for exactly max range`() {
        val from = LocalDate.now(ZoneOffset.UTC).minusDays(90)
        val to = LocalDate.now(ZoneOffset.UTC)
        assertDoesNotThrow { AnalyticsPeriod(from, to).validated(props) }
    }

    @Test
    fun `same-day period is valid`() {
        val date = LocalDate.of(2025, 6, 1)
        val period = AnalyticsPeriod(date, date)
        assertEquals(1, period.days)
        assertDoesNotThrow { period.validated(props) }
    }

    @Test
    fun `from greater than to is rejected by AnalyticsPeriod init`() {
        assertThrows<IllegalArgumentException> {
            AnalyticsPeriod(LocalDate.of(2025, 6, 30), LocalDate.of(2025, 6, 1))
        }
    }

    @Test
    fun `ANALYTICS_EPOCH is 2024-01-01`() {
        assertEquals(LocalDate.of(2024, 1, 1), AnalyticsPeriod.ANALYTICS_EPOCH)
    }

    @Test
    fun `allTime creates period from epoch to today`() {
        val period = AnalyticsPeriod.allTime()
        assertEquals(AnalyticsPeriod.ANALYTICS_EPOCH, period.from)
        assertEquals(LocalDate.now(ZoneOffset.UTC), period.to)
    }

    @Test
    fun `PostConstruct fails when defaultRangeDays exceeds maxRangeDays`() {
        val invalid = QueryGuardrailProperties(maxRangeDays = 30, defaultRangeDays = 90, slowThresholdMs = 3000)
        assertThrows<IllegalArgumentException> { invalid.validate() }
    }

    @Test
    fun `PostConstruct fails when defaultRangeDays is zero`() {
        val invalid = QueryGuardrailProperties(maxRangeDays = 90, defaultRangeDays = 0, slowThresholdMs = 3000)
        assertThrows<IllegalArgumentException> { invalid.validate() }
    }

    @Test
    fun `PostConstruct passes for valid config`() {
        assertDoesNotThrow { props.validate() }
    }
}
