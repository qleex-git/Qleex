package com.qleex.analytics.repository

import com.qleex.analytics.entity.DailyStat
import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDate
import java.util.UUID

interface DailyStatRepository : JpaRepository<DailyStat, UUID> {

    fun findByStatDate(statDate: LocalDate): DailyStat?

    fun findAllByStatDateBetweenOrderByStatDateAsc(from: LocalDate, to: LocalDate): List<DailyStat>
}
