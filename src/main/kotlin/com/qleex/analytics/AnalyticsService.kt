package com.qleex.analytics

import com.qleex.analytics.dto.*
import com.qleex.analytics.query.*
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
