package com.qleex.admin.dto

import com.qleex.masters.entity.MasterProfile
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

data class AdminUserDto(
    val id: UUID,
    val role: Role,
    val status: UserStatus,
    val telegramClientChatId: Long?,
    val telegramMasterChatId: Long?,
    val accountContext: String,
    val createdAt: Instant,
    val identifiers: List<IdentifierDto>,
    val platformFeePercent: BigDecimal?,
    val masterProfileId: UUID? = null,
    val featured: Boolean? = null,
) {
    data class IdentifierDto(
        val provider: String,
        val value: String,
        val verified: Boolean,
    )

    companion object {
        fun from(user: User, identities: List<UserAuthIdentity>, masterProfile: MasterProfile? = null) = AdminUserDto(
            id = user.id!!,
            role = user.role,
            status = user.status,
            telegramClientChatId = user.telegramClientChatId,
            telegramMasterChatId = user.telegramMasterChatId,
            accountContext = user.accountContext.name,
            createdAt = user.createdAt,
            identifiers = identities.map {
                IdentifierDto(it.provider.name, it.providerUserId, it.verified)
            },
            platformFeePercent = masterProfile?.platformFeePercent,
            masterProfileId = masterProfile?.id,
            featured = masterProfile?.isFeatured,
        )
    }
}

data class StatsDto(
    val totalUsers: Long,
    val totalMasters: Long,
    val totalBookings: Long,
    val pendingBookings: Long,
)

data class ChangeRoleDto(
    val role: Role,
    @field:NotBlank(message = "Reason is required")
    @field:Size(max = 500)
    val reason: String,
)

data class ChangeStatusDto(
    val status: UserStatus,
    @field:NotBlank(message = "Reason is required")
    @field:Size(max = 500)
    val reason: String,
)

data class ChangePlatformFeeDto(
    val platformFeePercent: BigDecimal,
    @field:NotBlank(message = "Reason is required")
    @field:Size(max = 500)
    val reason: String,
)

data class ModeratePortfolioDto(
    val status: com.qleex.masters.enums.ModerationStatus,
    @field:NotBlank(message = "Reason is required")
    @field:Size(max = 500)
    val reason: String,
)
