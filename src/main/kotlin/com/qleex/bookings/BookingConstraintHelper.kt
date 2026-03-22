package com.qleex.bookings

import org.springframework.dao.DataIntegrityViolationException

object BookingConstraintHelper {
    fun isOverlapViolation(ex: DataIntegrityViolationException): Boolean {
        var cause: Throwable? = ex
        while (cause != null) {
            if (cause.message?.contains("no_master_double_booking") == true) return true
            cause = cause.cause
        }
        return false
    }
}
