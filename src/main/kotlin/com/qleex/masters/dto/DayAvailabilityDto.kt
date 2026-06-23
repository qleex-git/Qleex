package com.qleex.masters.dto

import java.time.LocalDate

data class DayAvailabilityDto(
    val date: LocalDate,
    val status: DayStatus,
) {
    /**
     * OPEN — working day with remaining capacity.
     * CLOSED — day off / vacation / no schedule (master takes no bookings).
     * FULLY_BOOKED — working day whose per-master daily cap (feature #13) is reached;
     *   the master accepts no more bookings that day even though it is a working day.
     */
    enum class DayStatus { OPEN, CLOSED, FULLY_BOOKED }
}
