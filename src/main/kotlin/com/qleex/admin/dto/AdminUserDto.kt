package com.qleex.admin.dto

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.AddressVerificationStatus
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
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
    /** Account display name (User.name) — admin lists show it left, email right. Null for legacy/no-name rows. */
    val name: String? = null,
    val telegramClientChatId: Long?,
    val telegramMasterChatId: Long?,
    val accountContext: String,
    val createdAt: Instant,
    /** Denormalized signup-channel attribution captured at registration (V24); null for legacy rows. */
    val registrationProvider: String? = null,
    val identifiers: List<IdentifierDto>,
    /** Account avatar (User.avatarUrl) — distinct from the master profile avatar. */
    val avatarUrl: String? = null,
    val platformFeePercent: BigDecimal?,
    val feePromotionEndsAt: Instant? = null,
    val masterProfileId: UUID? = null,
    val featured: Boolean? = null,
    /** Phase 3b — time-bound staff role expiry (null = permanent). */
    val roleExpiresAt: Instant? = null,
    /** Embedded master profile block (avatar/moderation/address) — null for non-masters. */
    val masterProfile: AdminMasterProfileDto? = null,
    /** True when something needs admin confirmation (moderation PENDING / address unverified /
     *  unverified email or phone). Drives the yellow flags in the list + sidebar. */
    val needsAttention: Boolean = false,
) {
    data class IdentifierDto(
        val provider: String,
        val value: String,
        val verified: Boolean,
    )

    companion object {
        fun from(user: User, identities: List<UserAuthIdentity>, masterProfile: MasterProfile? = null): AdminUserDto {
            val masterPending = masterProfile?.moderationStatus == MasterModerationStatus.PENDING
            val addressUnverified = masterProfile?.addressVerification == AddressVerificationStatus.NEEDS_VERIFICATION
            val unverifiedContact = identities.any {
                (it.provider == AuthProvider.EMAIL || it.provider == AuthProvider.PHONE) && !it.verified
            }
            return AdminUserDto(
                id = user.id!!,
                role = user.role,
                status = user.status,
                name = user.name,
                telegramClientChatId = user.telegramClientChatId,
                telegramMasterChatId = user.telegramMasterChatId,
                accountContext = user.accountContext.name,
                createdAt = user.createdAt,
                registrationProvider = user.registrationProvider?.name,
                identifiers = identities.map {
                    IdentifierDto(it.provider.name, it.providerUserId, it.verified)
                },
                avatarUrl = user.avatarUrl,
                platformFeePercent = masterProfile?.platformFeePercent,
                feePromotionEndsAt = masterProfile?.feePromotionEndsAt,
                masterProfileId = masterProfile?.id,
                featured = masterProfile?.isFeatured,
                roleExpiresAt = user.roleExpiresAt,
                masterProfile = masterProfile?.let { AdminMasterProfileDto.from(it) },
                needsAttention = masterPending || addressUnverified || unverifiedContact,
            )
        }
    }
}

/**
 * Master profile block embedded in the admin user-detail response so the admin
 * manages avatar / moderation / address from one page (no separate tabs).
 */
data class AdminMasterProfileDto(
    val id: UUID,
    val displayName: String,
    val city: String,
    val bio: String?,
    val avatarUrl: String?,
    val slug: String?,
    val isActive: Boolean,
    val moderationStatus: String,
    val moderationReasonNote: String?,
    val profileCompleteness: Int,
    // address
    val address: String?,
    val shortAddress: String?,
    val latitude: Double?,
    val longitude: Double?,
    val geoSource: String?,
    val precisionLevel: String,
    val addressVerification: String,
    val landmark: String?,
    val serviceRadiusKm: Int?,
) {
    companion object {
        fun from(p: MasterProfile) = AdminMasterProfileDto(
            id = p.id!!,
            displayName = p.displayName,
            city = p.city,
            bio = p.bio,
            avatarUrl = p.avatarUrl,
            slug = p.slug,
            isActive = p.isActive,
            moderationStatus = p.moderationStatus.name,
            moderationReasonNote = p.moderationReasonNote,
            profileCompleteness = p.profileCompletenessPercent,
            address = p.address,
            shortAddress = p.shortAddress,
            latitude = p.latitude,
            longitude = p.longitude,
            geoSource = p.geoSource?.name,
            precisionLevel = p.precisionLevel.name,
            addressVerification = p.addressVerification.name,
            landmark = p.landmark,
            serviceRadiusKm = p.serviceRadiusKm,
        )
    }
}

/** Sidebar "needs attention" counters. */
data class PendingCountsDto(
    val moderationPending: Long,
    val addressesNeedingVerification: Long,
    val portfolioPending: Long,
)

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

/** Admin asks the platform to nudge a user to verify a contact channel. */
data class RequestVerificationDto(
    @field:jakarta.validation.constraints.Pattern(
        regexp = "EMAIL|PHONE",
        message = "channel must be EMAIL or PHONE",
    )
    val channel: String,
    /** Optional operator note recorded on the dangerous-action audit row
     *  (why this verification nudge was sent). */
    @field:jakarta.validation.constraints.Size(max = 500, message = "reason too long")
    val reason: String? = null,
)

data class ModeratePortfolioDto(
    val status: com.qleex.masters.enums.ModerationStatus,
    @field:NotBlank(message = "Reason is required")
    @field:Size(max = 500)
    val reason: String,
)
