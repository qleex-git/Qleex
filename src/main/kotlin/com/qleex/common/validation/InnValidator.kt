package com.qleex.common.validation

/**
 * ИНН checksum validator per FNS specification.
 *
 * - 10-digit ИНН (юр.лица) — checksum digit at position [9] computed against
 *   weights [2,4,10,3,5,9,4,6,8] mod 11 mod 10.
 * - 12-digit ИНН (физ.лица / ИП) — TWO checksum digits:
 *   position [10] uses weights [7,2,4,10,3,5,9,4,6,8] mod 11 mod 10;
 *   position [11] uses weights [3,7,2,4,10,3,5,9,4,6,8] mod 11 mod 10.
 *
 * Returns null if valid; non-null error code otherwise.
 *
 * Specification source: ФНС России — приказ от 29.06.2012 № ММВ-7-6/435@.
 */
object InnValidator {

    private val WEIGHTS_10 = intArrayOf(2, 4, 10, 3, 5, 9, 4, 6, 8)
    private val WEIGHTS_12_FIRST = intArrayOf(7, 2, 4, 10, 3, 5, 9, 4, 6, 8)
    private val WEIGHTS_12_SECOND = intArrayOf(3, 7, 2, 4, 10, 3, 5, 9, 4, 6, 8)

    fun validate(inn: String): String? {
        if (!inn.matches(Regex("^\\d+$"))) return "INN_NOT_NUMERIC"

        return when (inn.length) {
            10 -> validateLegalEntity(inn)
            12 -> validateIndividual(inn)
            else -> "INN_BAD_LENGTH"
        }
    }

    private fun validateLegalEntity(inn: String): String? {
        val digits = inn.map(Character::getNumericValue)
        val checksum = computeChecksum(digits.subList(0, 9), WEIGHTS_10)
        return if (checksum == digits[9]) null else "INN_BAD_CHECKSUM"
    }

    private fun validateIndividual(inn: String): String? {
        val digits = inn.map(Character::getNumericValue)
        val first = computeChecksum(digits.subList(0, 10), WEIGHTS_12_FIRST)
        if (first != digits[10]) return "INN_BAD_CHECKSUM"
        val second = computeChecksum(digits.subList(0, 11), WEIGHTS_12_SECOND)
        if (second != digits[11]) return "INN_BAD_CHECKSUM"
        return null
    }

    private fun computeChecksum(digits: List<Int>, weights: IntArray): Int {
        require(digits.size == weights.size) {
            "ИНН checksum: digits and weights must have same length"
        }
        val sum = digits.zip(weights.toTypedArray()).sumOf { (d, w) -> d * w }
        return (sum % 11) % 10
    }
}
