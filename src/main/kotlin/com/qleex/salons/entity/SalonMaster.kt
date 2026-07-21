package com.qleex.salons.entity

import com.qleex.bookings.enums.SlotType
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
import java.util.UUID

@Entity
@Table(name = "salon_masters")
class SalonMaster(
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "salon_id", nullable = false)
    val salon: Salon,

    @Column(name = "display_name", nullable = false)
    var displayName: String,

    @Column(name = "avatar_url")
    var avatarUrl: String? = null,

    @Column
    var bio: String? = null,

    @Column(name = "sort_order", nullable = false)
    var sortOrder: Int = 0,

    @Column(name = "buffer_minutes", nullable = false)
    var bufferMinutes: Int = 0,

    /**
     * «Шаг записи» — offset between two candidate free slots, in MINUTES.
     * Allowed: 5 / 10 / 15 / 20 / 30 / 60 (`salon_masters_slot_step_minutes_check`, V84).
     * Deliberately NOT inherited from the salon owner's `MasterProfile.slotStepMinutes`:
     * a salon master keeps their own schedule, buffer and vacation, so imposing the
     * owner's cadence on the whole team would fragment everybody else's calendar.
     * Default 15 = the engine grid the salon path used before this column existed.
     */
    @Column(name = "slot_step_minutes", nullable = false)
    var slotStepMinutes: Int = 15,

    /**
     * «Тип слотов» — which candidate starts are enumerated. FIXED (default) = the
     * even [slotStepMinutes] grid; PACKED = starts anchored on the ends of the
     * bookings already in the window. `salon_masters_slot_type_check` (V85).
     * Per salon master for the same reason as [slotStepMinutes].
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "slot_type", nullable = false)
    var slotType: SlotType = SlotType.FIXED,

    @Column(name = "vacation_start")
    var vacationStart: LocalDate? = null,

    @Column(name = "vacation_end")
    var vacationEnd: LocalDate? = null,

    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
