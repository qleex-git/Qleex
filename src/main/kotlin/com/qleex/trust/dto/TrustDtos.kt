package com.qleex.trust.dto

import com.qleex.trust.entity.AbuseReport
import com.qleex.trust.entity.UserRestriction
import com.qleex.trust.enums.AbuseReportStatus
import com.qleex.trust.enums.AbuseTargetType
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class UserRestrictionDto(
    val id: UUID,
    val type: String,
    val reason: String,
    val createdById: UUID,
    val createdAt: Instant,
    val expiresAt: Instant?,
    val liftedAt: Instant?,
) {
    companion object {
        fun from(r: UserRestriction) = UserRestrictionDto(
            id = requireNotNull(r.id), type = r.type.name, reason = r.reason,
            createdById = requireNotNull(r.createdBy.id),
            createdAt = r.createdAt, expiresAt = r.expiresAt, liftedAt = r.liftedAt,
        )
    }
}

data class CreateAbuseReportDto(
    @field:NotNull val targetType: AbuseTargetType,
    val targetUserId: UUID? = null,
    val contextId: UUID? = null,
    @field:NotBlank @field:Size(max = 1000) val reason: String,
)

data class AbuseReportActionDto(
    @field:NotNull val status: AbuseReportStatus,
)

data class AbuseReportDto(
    val id: UUID,
    val reporterId: UUID,
    val targetUserId: UUID?,
    val targetType: String,
    val contextId: UUID?,
    val reason: String,
    val status: String,
    val createdAt: Instant,
    val reviewedAt: Instant?,
) {
    companion object {
        fun from(r: AbuseReport) = AbuseReportDto(
            id = requireNotNull(r.id), reporterId = requireNotNull(r.reporter.id), targetUserId = r.targetUserId,
            targetType = r.targetType.name, contextId = r.contextId, reason = r.reason,
            status = r.status.name, createdAt = r.createdAt, reviewedAt = r.reviewedAt,
        )
    }
}

data class AbuseReportPageDto(
    val items: List<AbuseReportDto>,
    val totalElements: Long,
    val page: Int,
    val size: Int,
)
