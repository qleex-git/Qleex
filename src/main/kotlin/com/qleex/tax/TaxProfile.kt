package com.qleex.tax

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * Per-master НПД settings for the «Налоговая копилка». PK == master_profiles.id (one row per master,
 * lazily created on first settings write). Holds only the opt-in flag + an optional manual deduction
 * remainder — the reserve estimate itself is computed on read, never stored.
 */
@Entity
@Table(name = "tax_profiles")
class TaxProfile(
    @Id
    @Column(name = "master_id", nullable = false, updatable = false)
    val masterId: UUID,

    @Column(name = "npd_enabled", nullable = false)
    var npdEnabled: Boolean = false,

    /** Remaining 10 000 ₽ deduction in kopecks; null → derive from YTD platform income. */
    @Column(name = "deduction_remaining_kopecks")
    var deductionRemainingKopecks: Long? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),
)
