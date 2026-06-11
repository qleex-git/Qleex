package com.qleex.masters.web

import com.qleex.masters.enums.ServiceCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ServiceCategoryConverterTest {

    private val converter = ServiceCategoryConverter()

    @Test
    fun `maps legacy v1 aliases to v2`() {
        assertEquals(ServiceCategory.HAIRCUTS, converter.convert("HAIR"))
        assertEquals(ServiceCategory.MANICURE, converter.convert("NAILS"))
        assertEquals(ServiceCategory.BROWS, converter.convert("BROWS_LASHES"))
        assertEquals(ServiceCategory.COSMETOLOGY, converter.convert("SKINCARE"))
    }

    @Test
    fun `passes through valid v2 values (case-insensitive, trimmed)`() {
        assertEquals(ServiceCategory.MANICURE, converter.convert("MANICURE"))
        assertEquals(ServiceCategory.TATTOO, converter.convert(" tattoo "))
    }

    @Test
    fun `unknown value still throws (400)`() {
        assertThrows(IllegalArgumentException::class.java) { converter.convert("NOT_A_CATEGORY") }
    }
}
