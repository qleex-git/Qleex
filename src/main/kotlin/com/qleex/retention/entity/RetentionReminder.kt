package com.qleex.retention.entity

import com.qleex.masters.entity.MasterProfile
import com.qleex.retention.enums.ReminderStatus
import com.qleex.retention.enums.ReminderTriggerType
import com.qleex.users.entity.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType.LAZY
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType.UUID
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalDate
import java.util.UUID as JavaUUID

@Entity
@Table(name = "retention_reminders")
class RetentionReminder(
    @ManyToOne(fetch = LAZY)
    @JoinColumn(name = "client_id")
    val client: User,

    @ManyToOne(fetch = LAZY)
    @JoinColumn(name = "master_id")
    val master: MasterProfile,

    @Column(name = "service_id")
    val serviceId: JavaUUID? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type")
    val triggerType: ReminderTriggerType,

    @Enumerated(EnumType.STRING)
    var status: ReminderStatus = ReminderStatus.QUEUED,

    @Column(name = "overdue_days")
    val overdueDays: Int,

    @Column(name = "predicted_next_visit_at")
    val predictedNextVisitAt: LocalDate? = null,

    @Column(name = "next_slot_at")
    val nextSlotAt: Instant? = null,

    @Column(name = "created_at")
    val createdAt: Instant = Instant.now(),

    @Column(name = "dispatched_at")
    var dispatchedAt: Instant? = null,

    @Column(name = "converted_booking_id")
    var convertedBookingId: JavaUUID? = null,

    @Column(name = "converted_at")
    var convertedAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = UUID)
    val id: JavaUUID? = null,
)
