package com.qleex.bookings

import org.springframework.dao.DataIntegrityViolationException

object BookingConstraintHelper {
    fun isOverlapViolation(ex: DataIntegrityViolationException): Boolean {
        var cause: Throwable? = ex
        while (cause != null) {
            val msg = cause.message
            if (msg?.contains("no_master_double_booking") == true) return true
            if (msg?.contains("no_salon_master_double_booking") == true) return true
            cause = cause.cause
        }
        return false
    }

    /**
     * The V66 partial unique index `uq_users_stub_phone_per_master` — two concurrent walk-ins for the
     * same master+phone race to create a phone-stub; the loser hits this. The stub INSERT is deferred and
     * flushes during the booking `saveAndFlush`, so the violation surfaces in the same catch as overlap.
     */
    fun isStubPhoneRaceViolation(ex: DataIntegrityViolationException): Boolean {
        var cause: Throwable? = ex
        while (cause != null) {
            if (cause.message?.contains("uq_users_stub_phone_per_master") == true) return true
            cause = cause.cause
        }
        return false
    }
}
