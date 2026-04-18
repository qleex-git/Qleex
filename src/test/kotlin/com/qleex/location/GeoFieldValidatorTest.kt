package com.qleex.location

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class GeoFieldValidatorTest {

    @Test
    fun `valid coords + address pass`() {
        assertDoesNotThrow {
            GeoFieldValidator.validate(
                address = "Москва, Тверская 7",
                latitude = 55.765,
                longitude = 37.605,
            )
        }
    }

    @Test
    fun `both null coords pass`() {
        assertDoesNotThrow {
            GeoFieldValidator.validate(
                address = null, latitude = null, longitude = null,
            )
        }
    }

    @Test
    fun `lat without lng fails`() {
        assertThrows<IllegalArgumentException> {
            GeoFieldValidator.validate(
                address = "Москва", latitude = 55.0, longitude = null,
            )
        }
    }

    @Test
    fun `lng without lat fails`() {
        assertThrows<IllegalArgumentException> {
            GeoFieldValidator.validate(
                address = "Москва", latitude = null, longitude = 37.0,
            )
        }
    }

    @Test
    fun `latitude out of range fails`() {
        assertThrows<IllegalArgumentException> {
            GeoFieldValidator.validate(
                address = "x", latitude = 91.0, longitude = 37.0,
            )
        }
        assertThrows<IllegalArgumentException> {
            GeoFieldValidator.validate(
                address = "x", latitude = -91.0, longitude = 37.0,
            )
        }
    }

    @Test
    fun `longitude out of range fails`() {
        assertThrows<IllegalArgumentException> {
            GeoFieldValidator.validate(
                address = "x", latitude = 55.0, longitude = 181.0,
            )
        }
    }

    @Test
    fun `missing address with coords fails by default`() {
        assertThrows<IllegalArgumentException> {
            GeoFieldValidator.validate(
                address = null, latitude = 55.0, longitude = 37.0,
            )
        }
    }

    @Test
    fun `missing address with coords passes when opt-out`() {
        assertDoesNotThrow {
            GeoFieldValidator.validate(
                address = null, latitude = 55.0, longitude = 37.0,
                requireAddressWhenCoordsPresent = false,
            )
        }
    }

    @Test
    fun `confidence out of range fails`() {
        assertThrows<IllegalArgumentException> {
            GeoFieldValidator.validate(
                address = "x", latitude = 55.0, longitude = 37.0, confidence = 1.1,
            )
        }
        assertThrows<IllegalArgumentException> {
            GeoFieldValidator.validate(
                address = "x", latitude = 55.0, longitude = 37.0, confidence = -0.1,
            )
        }
    }

    @Test
    fun `accessNotes value longer than 200 fails`() {
        assertThrows<IllegalArgumentException> {
            GeoFieldValidator.validate(
                address = "x", latitude = 55.0, longitude = 37.0,
                accessNotes = mapOf("comment" to "x".repeat(201)),
            )
        }
    }

    @Test
    fun `accessNotes numeric value also length-checked via toString`() {
        assertDoesNotThrow {
            GeoFieldValidator.validate(
                address = "x", latitude = 55.0, longitude = 37.0,
                accessNotes = mapOf("floor" to 5, "apartment" to 45),
            )
        }
    }
}
