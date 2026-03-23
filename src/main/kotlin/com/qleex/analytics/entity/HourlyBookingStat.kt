package com.qleex.analytics.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDate
import java.util.UUID

@Entity
@Table(name = "hourly_booking_stats")
class HourlyBookingStat(
    @Column(name = "stat_date", nullable = false)
    val statDate: LocalDate,

    @Column(name = "hour_of_day", nullable = false)
    val hourOfDay: Int,

    @Column(name = "bookings_created", nullable = false)
    var bookingsCreated: Int = 0,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
