package com.qleex.clientnotes

import java.time.LocalDate

object BirthdayDateResolver {
    fun matchesToday(birthday: LocalDate, today: LocalDate): Boolean {
        if (birthday.monthValue == today.monthValue && birthday.dayOfMonth == today.dayOfMonth) return true
        if (birthday.monthValue == 2 && birthday.dayOfMonth == 29 &&
            !today.isLeapYear && today.monthValue == 3 && today.dayOfMonth == 1) return true
        return false
    }
}
