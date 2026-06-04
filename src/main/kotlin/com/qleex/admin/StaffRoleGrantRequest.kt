package com.qleex.admin

import com.qleex.users.enums.Role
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
 * A pending/resolved request to grant a high-privilege role (ADMIN/SUPER_ADMIN) under dual control.
 * Created by SUPER_ADMIN A; approved by a DIFFERENT SUPER_ADMIN B (two-operator). The role is applied
 * only at approval (re-validated in one tx). Mirrors the V56 email-campaign approval shape.
 */
@Entity
@Table(name = "staff_role_grant_requests")
class StaffRoleGrantRequest(
    @Column(name = "target_user_id", nullable = false)
    val targetUserId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(name = "requested_role", nullable = false)
    val requestedRole: Role,

    @Column(name = "requested_by_user_id", nullable = false)
    val requestedByUserId: UUID,

    @Column(name = "reason", nullable = false)
    val reason: String,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    var status: StaffRoleGrantStatus = StaffRoleGrantStatus.PENDING,

    @Column(name = "approved_by_user_id")
    var approvedByUserId: UUID? = null,

    @Column(name = "resolution_notes")
    var resolutionNotes: String? = null,

    @Column(name = "resolved_at")
    var resolvedAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)

enum class StaffRoleGrantStatus { PENDING, APPROVED, REJECTED, EXPIRED }
