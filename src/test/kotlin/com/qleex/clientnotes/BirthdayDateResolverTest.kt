package com.qleex.clientnotes

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.time.LocalDate

class BirthdayDateResolverTest {
    @Test fun `matches same month and day`() =
        assertTrue(BirthdayDateResolver.matchesToday(LocalDate.of(1990, 6, 15), LocalDate.of(2026, 6, 15)))

    @Test fun `does not match different day`() =
        assertFalse(BirthdayDateResolver.matchesToday(LocalDate.of(1990, 6, 15), LocalDate.of(2026, 6, 16)))

    @Test fun `feb 29 matches mar 1 in non-leap year`() =
        assertTrue(BirthdayDateResolver.matchesToday(LocalDate.of(2000, 2, 29), LocalDate.of(2025, 3, 1)))

    @Test fun `feb 29 matches feb 29 in leap year`() =
        assertTrue(BirthdayDateResolver.matchesToday(LocalDate.of(2000, 2, 29), LocalDate.of(2024, 2, 29)))

    @Test fun `feb 29 does not match feb 28 in non-leap year`() =
        assertFalse(BirthdayDateResolver.matchesToday(LocalDate.of(2000, 2, 29), LocalDate.of(2025, 2, 28)))
}
