package com.qleex.admin

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface StaffRoleGrantRequestRepository : JpaRepository<StaffRoleGrantRequest, UUID> {

    fun findByStatusOrderByCreatedAtDesc(status: StaffRoleGrantStatus): List<StaffRoleGrantRequest>

    fun existsByTargetUserIdAndStatus(targetUserId: UUID, status: StaffRoleGrantStatus): Boolean

    // Approve/reject lock the row so two approvers can't double-apply the same grant.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM StaffRoleGrantRequest r WHERE r.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): StaffRoleGrantRequest?

    // Swept by StaffAccessExpiryScheduler — PENDING requests past their TTL.
    @Query("SELECT r FROM StaffRoleGrantRequest r WHERE r.status = com.qleex.admin.StaffRoleGrantStatus.PENDING AND r.expiresAt < :now")
    fun findExpired(@Param("now") now: Instant): List<StaffRoleGrantRequest>
}
