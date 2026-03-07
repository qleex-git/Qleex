package com.qleex.masters

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class PortfolioKeyPartsTest {

    @Test
    fun `valid key is parsed correctly`() {
        val result = PortfolioKeyParts.parse("portfolio/original/abc-123/photo.png")
        assertEquals("abc-123", result.masterId)
        assertEquals("photo", result.filename)
        assertEquals("portfolio/thumb/abc-123/photo.jpg", result.thumbKey)
        assertEquals("portfolio/medium/abc-123/photo.jpg", result.mediumKey)
    }

    @Test
    fun `short key throws IllegalArgumentException`() {
        assertThrows<IllegalArgumentException> {
            PortfolioKeyParts.parse("portfolio/original")
        }
    }

    @Test
    fun `wrong prefix throws IllegalArgumentException`() {
        assertThrows<IllegalArgumentException> {
            PortfolioKeyParts.parse("uploads/images/abc/photo.png")
        }
    }

    @Test
    fun `multi-dot filename preserves dots except extension`() {
        val result = PortfolioKeyParts.parse("portfolio/original/id/abc.def.png")
        assertEquals("abc.def", result.filename)
    }
}
