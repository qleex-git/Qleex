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
}
