package com.qleex.finance.payroll.repository

import com.qleex.finance.payroll.entity.SalonMasterPayroll
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface SalonMasterPayrollRepository : JpaRepository<SalonMasterPayroll, UUID> {
    fun findBySalonMasterId(salonMasterId: UUID): SalonMasterPayroll?
    fun findAllBySalonId(salonId: UUID): List<SalonMasterPayroll>

    /**
     * Race-free upsert of a staff member's scheme (one row per salon_master_id). A read-then-save in
     * the service would let two concurrent first-time writes collide on the UNIQUE constraint and
     * surface a 500; `ON CONFLICT` makes it a single atomic statement. Scheme-field consistency is
     * still enforced by the `payroll_scheme_fields` CHECK. Caller re-reads to return the row.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
        value = """
        INSERT INTO salon_master_payroll
            (id, salon_master_id, salon_id, scheme_type, percent_bps, salary_kopecks, updated_at)
        VALUES (gen_random_uuid(), :salonMasterId, :salonId, :schemeType, :percentBps, :salaryKopecks, now())
        ON CONFLICT (salon_master_id) DO UPDATE SET
            scheme_type    = EXCLUDED.scheme_type,
            percent_bps    = EXCLUDED.percent_bps,
            salary_kopecks = EXCLUDED.salary_kopecks,
            updated_at     = now()
        """,
        nativeQuery = true,
    )
    fun upsert(
        @Param("salonMasterId") salonMasterId: UUID,
        @Param("salonId") salonId: UUID,
        @Param("schemeType") schemeType: String,
        @Param("percentBps") percentBps: Int?,
        @Param("salaryKopecks") salaryKopecks: Long?,
    )
}
