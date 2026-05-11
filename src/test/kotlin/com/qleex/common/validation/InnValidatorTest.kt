package com.qleex.common.validation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * ИНН checksum validator — sanity matrix against known-valid published ИНН's.
 *
 * Test data sources:
 * - Yandex (ООО «Яндекс») — ИНН 7736207543 (10 digits, public)
 * - Сбербанк — ИНН 7707083893 (10 digits, public)
 * - Test физ.лицо ИНН from FNS docs — 500100732259 (12 digits)
 *
 * These are well-known published ИНН's; using them as fixtures is standard
 * practice for testing checksum validators.
 */
class InnValidatorTest {

    @Test
    fun `valid 10-digit ООО ИНН passes`() {
        assertNull(InnValidator.validate("7736207543"))
        assertNull(InnValidator.validate("7707083893"))
    }

    @Test
    fun `valid 12-digit физ-лицо ИНН passes`() {
        assertNull(InnValidator.validate("500100732259"))
    }

    @Test
    fun `non-numeric ИНН rejected`() {
        assertEquals("INN_NOT_NUMERIC", InnValidator.validate("77AB207543"))
        assertEquals("INN_NOT_NUMERIC", InnValidator.validate("invalid"))
    }

    @Test
    fun `wrong length rejected`() {
        assertEquals("INN_BAD_LENGTH", InnValidator.validate("123"))
        assertEquals("INN_BAD_LENGTH", InnValidator.validate("12345678"))
        assertEquals("INN_BAD_LENGTH", InnValidator.validate("12345678901"))
        assertEquals("INN_BAD_LENGTH", InnValidator.validate("1234567890123"))
    }

    @Test
    fun `bad checksum on 10-digit rejected`() {
        // Last digit flipped — checksum no longer matches.
        assertEquals("INN_BAD_CHECKSUM", InnValidator.validate("7736207544"))
        // 1234567890 — арифметически невалидная checksum.
        assertEquals("INN_BAD_CHECKSUM", InnValidator.validate("1234567890"))
    }

    @Test
    fun `bad checksum on 12-digit rejected`() {
        // Last digit flipped.
        assertEquals("INN_BAD_CHECKSUM", InnValidator.validate("500100732250"))
        // Penultimate digit (first checksum) flipped.
        assertEquals("INN_BAD_CHECKSUM", InnValidator.validate("500100732269"))
        // 123456789012 — арифметически невалидная checksum.
        assertEquals("INN_BAD_CHECKSUM", InnValidator.validate("123456789012"))
    }

    @Test
    fun `empty string rejected`() {
        assertEquals("INN_NOT_NUMERIC", InnValidator.validate(""))
    }
}
