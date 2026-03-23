package com.qleex.analytics

import com.qleex.analytics.dto.BookingAnalyticsDto
import com.qleex.analytics.dto.FunnelDto
import com.qleex.analytics.dto.MasterAnalyticsDto
import com.qleex.analytics.dto.OverviewDto
import com.qleex.analytics.dto.RealtimeDto
import com.qleex.analytics.dto.ServiceAnalyticsDto
import com.qleex.analytics.dto.UserAnalyticsDto
import com.qleex.analytics.query.BookingQueries
import com.qleex.analytics.query.FunnelQueries
import com.qleex.analytics.query.MasterQueries
import com.qleex.analytics.query.OverviewQueries
import com.qleex.analytics.query.RealtimeQueries
import com.qleex.analytics.query.ServiceQueries
import com.qleex.analytics.query.UserQueries
import org.springframework.stereotype.Service
import java.time.LocalDate

/**
 * Facade over domain-specific query classes.
 * Each method constructs an AnalyticsPeriod and delegates to the appropriate query component.
 */
@Service
class AnalyticsService(
    private val overviewQueries: OverviewQueries,
    private val userQueries: UserQueries,
    private val bookingQueries: BookingQueries,
    private val masterQueries: MasterQueries,
    private val funnelQueries: FunnelQueries,
    private val serviceQueries: ServiceQueries,
    private val realtimeQueries: RealtimeQueries,
) {

    fun getOverview(from: LocalDate, to: LocalDate): OverviewDto =
        overviewQueries.getOverview(AnalyticsPeriod(from, to))

    fun getUserAnalytics(from: LocalDate, to: LocalDate): UserAnalyticsDto =
        userQueries.getUserAnalytics(AnalyticsPeriod(from, to))

    fun getBookingAnalytics(from: LocalDate, to: LocalDate): BookingAnalyticsDto =
        bookingQueries.getBookingAnalytics(AnalyticsPeriod(from, to))

    fun getMasterAnalytics(from: LocalDate, to: LocalDate): MasterAnalyticsDto =
        masterQueries.getMasterAnalytics(AnalyticsPeriod(from, to))

    fun getFunnel(from: LocalDate, to: LocalDate): FunnelDto =
        funnelQueries.getFunnel(AnalyticsPeriod(from, to))

    fun getServiceAnalytics(from: LocalDate, to: LocalDate): ServiceAnalyticsDto =
        serviceQueries.getServiceAnalytics(AnalyticsPeriod(from, to))

    fun getRealtime(): RealtimeDto =
        realtimeQueries.getRealtime()
}
