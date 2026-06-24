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

    @Test
    fun `isStubPhoneRaceViolation — true for the V66 stub unique index, and the two detectors don't cross over`() {
        val stubViolation = DataIntegrityViolationException(
            "could not execute statement",
            RuntimeException("ERROR: duplicate key value violates unique constraint \"uq_users_stub_phone_per_master\""),
        )
        val overlapViolation = DataIntegrityViolationException(
            "could not execute statement",
            RuntimeException("conflicting key value violates exclusion constraint \"no_master_double_booking\""),
        )
        assertTrue(BookingConstraintHelper.isStubPhoneRaceViolation(stubViolation))
        assertFalse(BookingConstraintHelper.isStubPhoneRaceViolation(overlapViolation))
        assertFalse(BookingConstraintHelper.isOverlapViolation(stubViolation))
    }
}
