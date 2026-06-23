package com.qleex.masters.entity

import com.qleex.masters.enums.DayOfWeek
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
import java.time.LocalTime
import java.util.UUID

/**
 * T1.5 — a recurring weekly break: a window on one weekday that is subtracted from the master's
 * bookable slots every week (e.g. MONDAY 13:00–14:00 lunch). Rules are expanded lazily into
 * [com.qleex.bookings.SlotEngine.TimeBlockSlice]s at slot-computation time (RecurringBreakService),
 * never materialized as master_time_blocks rows. Multiple weekdays = multiple rows.
 */
@Entity
@Table(name = "master_recurring_breaks")
class MasterRecurringBreak(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Enumerated(EnumType.STRING)
    @Column(name = "day_of_week", nullable = false)
    val dayOfWeek: DayOfWeek,

    @Column(name = "start_time", nullable = false)
    val startTime: LocalTime,

    @Column(name = "end_time", nullable = false)
    val endTime: LocalTime,

    @Column(name = "note")
    val note: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
