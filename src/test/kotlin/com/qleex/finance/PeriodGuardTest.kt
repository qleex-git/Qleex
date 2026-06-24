package com.qleex.finance

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import java.time.Instant
import java.time.temporal.ChronoUnit

class PeriodGuardTest {

    private val from = Instant.parse("2026-01-01T00:00:00Z")

    @Test
    fun `accepts a normal range`() {
        assertDoesNotThrow { requireValidPeriod(from, from.plus(30, ChronoUnit.DAYS)) }
    }

    @Test
    fun `accepts exactly the max span`() {
        assertDoesNotThrow { requireValidPeriod(from, from.plus(MAX_PERIOD_DAYS, ChronoUnit.DAYS)) }
    }

    @Test
    fun `rejects to before or equal from`() {
        assertThrows(IllegalArgumentException::class.java) { requireValidPeriod(from, from) }
        assertThrows(IllegalArgumentException::class.java) { requireValidPeriod(from, from.minus(1, ChronoUnit.DAYS)) }
    }

    @Test
    fun `rejects a span over the max`() {
        assertThrows(IllegalArgumentException::class.java) {
            requireValidPeriod(from, from.plus(MAX_PERIOD_DAYS + 1, ChronoUnit.DAYS))
        }
    }

    @Test
    fun `rejects a span exceeding the max by less than a day (toDays truncation guard)`() {
        // 366 days + 1 hour: the old toDays()-based check floored to 366 and wrongly accepted this,
        // loading an extra calendar day beyond the documented maximum. The seconds-based check rejects it.
        assertThrows(IllegalArgumentException::class.java) {
            requireValidPeriod(from, from.plus(MAX_PERIOD_DAYS, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS))
        }
    }
}
