package com.qleex.bookings.recurring.entity

import com.qleex.bookings.recurring.enums.RecurringBookingStatus
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bookings.recurring.enums.SeriesCancelledBy
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

@Entity
@Table(name = "recurring_bookings")
class RecurringBooking(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "client_id", nullable = false)
    val client: User,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "service_id", nullable = false)
    val service: MasterService,

    @Column(name = "interval_weeks", nullable = false)
    val intervalWeeks: Int,

    @Enumerated(EnumType.STRING)
    @Column(name = "day_of_week", nullable = false)
    val dayOfWeek: DayOfWeek,

    @Column(name = "preferred_time", nullable = false)
    val preferredTime: LocalTime,

    @Column(name = "master_timezone", nullable = false)
    val masterTimezone: String,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: RecurringBookingStatus = RecurringBookingStatus.ACTIVE,

    @Column(name = "ends_on")
    val endsOn: LocalDate? = null,

    @Column(name = "next_occurrence_date", nullable = false)
    var nextOccurrenceDate: LocalDate,

    @Column(name = "last_generated_date")
    var lastGeneratedDate: LocalDate? = null,

    @Column(name = "consecutive_skips", nullable = false)
    var consecutiveSkips: Int = 0,

    @Enumerated(EnumType.STRING)
    @Column(name = "cancellation_reason")
    var cancellationReason: SeriesCancellationReason? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "cancelled_by")
    var cancelledBy: SeriesCancelledBy? = null,

    @Column(name = "cancelled_at")
    var cancelledAt: Instant? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
