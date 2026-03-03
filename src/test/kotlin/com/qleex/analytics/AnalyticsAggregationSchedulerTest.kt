package com.qleex.analytics

import com.qleex.analytics.entity.DailyStat
import com.qleex.analytics.repository.AnalyticsEventRepository
import com.qleex.analytics.repository.DailyStatRepository
import com.qleex.analytics.repository.HourlyBookingStatRepository
import jakarta.persistence.EntityManager
import jakarta.persistence.Query
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.LocalDate

class AnalyticsAggregationSchedulerTest {

    private val dailyStatRepository: DailyStatRepository = mock()
    private val hourlyBookingStatRepository: HourlyBookingStatRepository = mock()
    private val analyticsEventRepository: AnalyticsEventRepository = mock()
    private val em: EntityManager = mock()

    private lateinit var scheduler: AnalyticsAggregationScheduler

    @BeforeEach
    fun setUp() {
        scheduler = AnalyticsAggregationScheduler(
            dailyStatRepository, hourlyBookingStatRepository, analyticsEventRepository, em,
        )

        // Default mock for all native queries: return 0 for single results, empty for lists
        val mockQuery = mock<Query> {
            on { setParameter(any<Int>(), anyOrNull()) } doReturn it
            on { singleResult } doReturn 0L
            on { resultList } doReturn emptyList<Any>()
        }
        whenever(em.createNativeQuery(any<String>())).thenReturn(mockQuery)

        whenever(analyticsEventRepository.countDistinctActiveUsers(any(), any())).thenReturn(0)
        whenever(analyticsEventRepository.countByEventNameAndPeriod(any(), any(), any())).thenReturn(0)
        whenever(analyticsEventRepository.countDistinctSessionsByPlatform(any(), any(), any())).thenReturn(0)
    }

    @Test
    fun `aggregateDay creates new DailyStat when none exists`() {
        val date = LocalDate.of(2026, 1, 15)
        whenever(dailyStatRepository.findByStatDate(date)).thenReturn(null)

        scheduler.aggregateDay(date)

        verify(dailyStatRepository).save(argThat<DailyStat> {
            statDate == date && bookingsCreated == 0 && newUsers == 0 && activeMasters == 0
        })
    }

    @Test
    fun `aggregateDay updates existing DailyStat`() {
        val date = LocalDate.of(2026, 1, 15)
        val existingStat = DailyStat(statDate = date)
        existingStat.bookingsCreated = 5
        whenever(dailyStatRepository.findByStatDate(date)).thenReturn(existingStat)

        scheduler.aggregateDay(date)

        verify(dailyStatRepository).save(argThat<DailyStat> {
            this === existingStat && bookingsCreated == 0 // overwritten by mock returning 0
        })
    }
}
