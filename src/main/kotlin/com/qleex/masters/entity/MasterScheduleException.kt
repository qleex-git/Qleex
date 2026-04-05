package com.qleex.masters.entity

import com.qleex.masters.ScheduleExceptionData
import com.qleex.masters.enums.ScheduleExceptionType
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
@Table(name = "master_schedule_exceptions")
class MasterScheduleException(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "master_id", nullable = false)
    val master: MasterProfile,

    @Column(name = "exception_date", nullable = false)
    val exceptionDate: LocalDate,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    override val type: ScheduleExceptionType,

    @Column(name = "start_time")
    override val startTime: LocalTime? = null,

    @Column(name = "end_time")
    override val endTime: LocalTime? = null,

    @Column
    val note: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
) : ScheduleExceptionData
