package com.qleex.trust.repository

import com.qleex.trust.entity.AbuseReport
import com.qleex.trust.entity.UserRestriction
import com.qleex.trust.enums.AbuseReportStatus
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface UserRestrictionRepository : JpaRepository<UserRestriction, UUID> {
    fun findByUserIdOrderByCreatedAtDesc(userId: UUID): List<UserRestriction>
}

interface AbuseReportRepository : JpaRepository<AbuseReport, UUID> {
    fun findByStatusOrderByCreatedAtDesc(status: AbuseReportStatus, pageable: Pageable): Page<AbuseReport>
    fun findAllByOrderByCreatedAtDesc(pageable: Pageable): Page<AbuseReport>
    fun countByStatus(status: AbuseReportStatus): Long
}
