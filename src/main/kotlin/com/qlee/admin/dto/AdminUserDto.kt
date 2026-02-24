package com.qlee.admin.dto

import com.qlee.users.entity.User
import com.qlee.users.entity.UserAuthIdentity
import com.qlee.users.enums.Role
import com.qlee.users.enums.UserStatus
import java.time.Instant
import java.util.UUID

data class AdminUserDto(
    val id: UUID,
    val role: Role,
    val status: UserStatus,
    val telegramChatId: Long?,
    val createdAt: Instant,
    val identifiers: List<IdentifierDto>,
) {
    data class IdentifierDto(
        val provider: String,
        val value: String,
        val verified: Boolean,
    )

    companion object {
        fun from(user: User, identities: List<UserAuthIdentity>) = AdminUserDto(
            id = user.id!!,
            role = user.role,
            status = user.status,
            telegramChatId = user.telegramChatId,
            createdAt = user.createdAt,
            identifiers = identities.map {
                IdentifierDto(it.provider.name, it.providerUserId, it.verified)
            },
        )
    }
}

data class StatsDto(
    val totalUsers: Long,
    val totalMasters: Long,
    val totalBookings: Long,
    val pendingBookings: Long,
)

data class ChangeRoleDto(val role: Role)
data class ChangeStatusDto(val status: UserStatus)
