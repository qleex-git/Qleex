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
 * Immutable «расчётная ведомость» — a staff member's earnings for a closed period. Snapshots BOTH the
 * scheme params and the computed inputs at generation time, so a later scheme edit never rewrites
 * history (see plan: «PayrollStatement иммутабелен»). Every field is `val`; there is no update path.
 * `earnedKopecks` is what the salon owes the staff for the period (management accounting — the actual
 * payout is gated by `app.payments.enabled` and lives elsewhere).
 */
@Entity
@Table(name = "payroll_statements")
class PayrollStatement(
    @Column(name = "salon_id", nullable = false)
    val salonId: UUID,

    @Column(name = "salon_master_id", nullable = false)
    val salonMasterId: UUID,

    @Column(name = "period_from", nullable = false)
    val periodFrom: Instant,

    @Column(name = "period_to", nullable = false)
    val periodTo: Instant,

    @Enumerated(EnumType.STRING)
    @Column(name = "scheme_type", nullable = false)
    val schemeType: PayrollSchemeType,

    @Column(name = "percent_bps")
    val percentBps: Int?,

    @Column(name = "salary_kopecks")
    val salaryKopecks: Long?,

    @Column(name = "service_revenue_kopecks", nullable = false)
    val serviceRevenueKopecks: Long,

    @Column(name = "completed_bookings", nullable = false)
    val completedBookings: Int,

    @Column(name = "earned_kopecks", nullable = false)
    val earnedKopecks: Long,

    @Column(name = "generated_at", nullable = false, updatable = false)
    val generatedAt: Instant = Instant.now(),

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
