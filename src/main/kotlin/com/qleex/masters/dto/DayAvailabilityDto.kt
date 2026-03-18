package com.qleex.masters.dto

import java.time.LocalDate

data class DayAvailabilityDto(
    val date: LocalDate,
    val status: DayStatus,
) {
    enum class DayStatus { OPEN, CLOSED }
}
