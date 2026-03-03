package com.qleex.analytics.repository

import com.qleex.analytics.entity.HourlyBookingStat
import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDate
import java.util.UUID

interface HourlyBookingStatRepository : JpaRepository<HourlyBookingStat, UUID> {

    fun findByStatDateAndHourOfDay(statDate: LocalDate, hourOfDay: Int): HourlyBookingStat?

    fun findAllByStatDateBetweenOrderByStatDateAscHourOfDayAsc(
        from: LocalDate,
        to: LocalDate,
    ): List<HourlyBookingStat>
}
