package com.qleex.bookings

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException

class BookingConstraintHelperTest {

    @Test
    fun `detectsOverlapViolation — returns true when constraint name matches`() {
        val rootCause = RuntimeException(
            "ERROR: conflicting key value violates exclusion constraint \"no_master_double_booking\""
        )
        val ex = DataIntegrityViolationException("could not execute statement", rootCause)
        assertTrue(BookingConstraintHelper.isOverlapViolation(ex))
    }

    @Test
    fun `returnsFalseForOtherConstraints — returns false for unrelated violations`() {
        val rootCause = RuntimeException("ERROR: duplicate key value violates unique constraint \"users_pkey\"")
        val ex = DataIntegrityViolationException("could not execute statement", rootCause)
        assertFalse(BookingConstraintHelper.isOverlapViolation(ex))
    }
}
