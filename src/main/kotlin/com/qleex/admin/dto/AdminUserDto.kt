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
    /** Denormalized signup-channel attribution captured at registration (V24); null for legacy rows. */
    val registrationProvider: String? = null,
    val identifiers: List<IdentifierDto>,
    val platformFeePercent: BigDecimal?,
    val feePromotionEndsAt: Instant? = null,
    val masterProfileId: UUID? = null,
    val featured: Boolean? = null,
    /** Phase 3b — time-bound staff role expiry (null = permanent). */
    val roleExpiresAt: Instant? = null,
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
            registrationProvider = user.registrationProvider?.name,
            identifiers = identities.map {
                IdentifierDto(it.provider.name, it.providerUserId, it.verified)
            },
            platformFeePercent = masterProfile?.platformFeePercent,
            feePromotionEndsAt = masterProfile?.feePromotionEndsAt,
            masterProfileId = masterProfile?.id,
            featured = masterProfile?.isFeatured,
            roleExpiresAt = user.roleExpiresAt,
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

/** Phase 3b — set/clear a time-bound staff role expiry. Null [expiresAt] clears it (permanent). */
data class SetRoleExpiryDto(
    val expiresAt: java.time.Instant?,
    @field:NotBlank(message = "Reason is required")
    @field:jakarta.validation.constraints.Size(min = 5, max = 500)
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

/**
 * Sets, extends, or clears the master's 0%-commission promo window.
 *  - non-null timestamp → promo runs until that instant (effective fee = 0%)
 *  - null               → no active promo (Founding lifetime when paired
 *                          with platform_fee_percent = 0, or simple expiry)
 */
data class ChangeFeePromotionDto(
    val feePromotionEndsAt: Instant?,
    @field:NotBlank(message = "Reason is required")
    @field:Size(min = 5, max = 500, message = "Reason must be 5..500 chars")
    val reason: String,
)

data class ModeratePortfolioDto(
    val status: com.qleex.masters.enums.ModerationStatus,
    @field:NotBlank(message = "Reason is required")
    @field:Size(max = 500)
    val reason: String,
)
