package com.qleex.masters.dto

import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class BoundingBoxTest {

    @Test
    fun `parse valid MSK viewport`() {
        val bbox = BoundingBox.parse("55.5,37.4,55.8,37.8")!!
        assertEquals(55.5, bbox.minLat)
        assertEquals(37.4, bbox.minLng)
        assertEquals(55.8, bbox.maxLat)
        assertEquals(37.8, bbox.maxLng)
    }

    @Test
    fun `parse null or blank returns null`() {
        assertNull(BoundingBox.parse(null))
        assertNull(BoundingBox.parse(""))
        assertNull(BoundingBox.parse("   "))
    }

    @Test
    fun `parse trims whitespace between coords`() {
        val bbox = BoundingBox.parse(" 55.5 , 37.4 , 55.8 , 37.8 ")!!
        assertEquals(55.5, bbox.minLat)
    }

    @Test
    fun `parse wrong count throws`() {
        assertThrows<BusinessRuleException> { BoundingBox.parse("55.5,37.4,55.8") }
        assertThrows<BusinessRuleException> { BoundingBox.parse("55.5,37.4,55.8,37.8,0") }
    }

    @Test
    fun `parse non-numeric throws`() {
        assertThrows<BusinessRuleException> { BoundingBox.parse("a,b,c,d") }
    }

    @Test
    fun `validate rejects inverted lat`() {
        assertThrows<BusinessRuleException> {
            BoundingBox(minLat = 55.8, minLng = 37.4, maxLat = 55.5, maxLng = 37.8).validate()
        }
    }

    @Test
    fun `validate rejects out-of-range latitude`() {
        assertThrows<BusinessRuleException> {
            BoundingBox(minLat = -91.0, minLng = 37.4, maxLat = 55.8, maxLng = 37.8).validate()
        }
    }

    @Test
    fun `validate rejects too-large viewport`() {
        // More than 10 degrees per axis → rejected so the endpoint can't
        // be used as a "list every salon in Russia" probe.
        assertThrows<BusinessRuleException> {
            BoundingBox(minLat = 45.0, minLng = 37.4, maxLat = 56.0, maxLng = 37.8).validate()
        }
    }
}
