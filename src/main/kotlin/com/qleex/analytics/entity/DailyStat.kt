package com.qleex.analytics.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity
@Table(name = "daily_stats")
class DailyStat(
    @Column(name = "stat_date", nullable = false, unique = true)
    val statDate: LocalDate,

    @Column(name = "new_users", nullable = false)
    var newUsers: Int = 0,

    @Column(name = "active_users", nullable = false)
    var activeUsers: Int = 0,

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "users_by_provider", columnDefinition = "jsonb")
    var usersByProvider: String? = null,

    @Column(name = "bookings_created", nullable = false)
    var bookingsCreated: Int = 0,

    @Column(name = "bookings_confirmed", nullable = false)
    var bookingsConfirmed: Int = 0,

    @Column(name = "bookings_completed", nullable = false)
    var bookingsCompleted: Int = 0,

    @Column(name = "bookings_cancelled", nullable = false)
    var bookingsCancelled: Int = 0,

    @Column(name = "bookings_no_show", nullable = false)
    var bookingsNoShow: Int = 0,

    @Column(name = "avg_lead_time_minutes")
    var avgLeadTimeMinutes: Double? = null,

    @Column(name = "avg_confirm_minutes")
    var avgConfirmMinutes: Double? = null,

    @Column(name = "active_masters", nullable = false)
    var activeMasters: Int = 0,

    @Column(name = "new_masters", nullable = false)
    var newMasters: Int = 0,

    @Column(name = "funnel_page_view", nullable = false)
    var funnelPageView: Int = 0,

    @Column(name = "funnel_master_viewed", nullable = false)
    var funnelMasterViewed: Int = 0,

    @Column(name = "funnel_booking_started", nullable = false)
    var funnelBookingStarted: Int = 0,

    @Column(name = "funnel_booking_confirmed", nullable = false)
    var funnelBookingConfirmed: Int = 0,

    @Column(name = "funnel_booking_success", nullable = false)
    var funnelBookingSuccess: Int = 0,

    @Column(name = "web_sessions", nullable = false)
    var webSessions: Int = 0,

    @Column(name = "telegram_sessions", nullable = false)
    var telegramSessions: Int = 0,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
