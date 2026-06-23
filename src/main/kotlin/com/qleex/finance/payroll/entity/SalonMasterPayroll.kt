package com.qleex.finance.payroll.entity

import com.qleex.finance.payroll.enums.PayrollSchemeType
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * Earnings scheme for ONE salon staff member (`salon_master_id` UNIQUE). Mutable config — editing it
 * affects only FUTURE statements; generated [PayrollStatement]s snapshot their own scheme and never
 * change. `salonMasterId`/`salonId` are plain UUIDs (DB FKs enforce integrity + cascade) to avoid LAZY
 * proxies in the owner-scoped service.
 */
@Entity
@Table(name = "salon_master_payroll")
class SalonMasterPayroll(
    @Column(name = "salon_master_id", nullable = false, unique = true)
    val salonMasterId: UUID,

    @Column(name = "salon_id", nullable = false)
    val salonId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(name = "scheme_type", nullable = false)
    var schemeType: PayrollSchemeType,

    /** Basis points (4000 = 40%) for PERCENT_OF_REVENUE; null for SALARY. */
    @Column(name = "percent_bps")
    var percentBps: Int? = null,

    /** Flat salary in kopecks for SALARY; null for PERCENT_OF_REVENUE. */
    @Column(name = "salary_kopecks")
    var salaryKopecks: Long? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
