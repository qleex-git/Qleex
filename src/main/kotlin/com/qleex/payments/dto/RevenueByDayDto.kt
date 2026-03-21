package com.qleex.payments.dto

import java.time.LocalDate

data class RevenueByDayDto(
    val date: LocalDate,
    val totalRubles: Long,
    val paidBookingsCount: Int,
)
