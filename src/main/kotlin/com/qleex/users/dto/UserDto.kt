package com.qleex.users.dto

import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

data class UserDto(
    val id: UUID,
    val name: String?,
    val avatarUrl: String?,
    val role: Role,
    val status: UserStatus,
    val phone: String?,
    val email: String?,
    val telegramClientChatId: Long?,
    val telegramMasterChatId: Long?,
    val accountContext: String,
    val createdAt: Instant,
    val deletionScheduledAt: Instant?,
) {
    companion object {
        fun from(user: User, identities: List<UserAuthIdentity> = emptyList()) = UserDto(
            id = user.id!!,
            name = user.name,
            avatarUrl = user.avatarUrl,
            role = user.role,
            status = user.status,
            phone = identities.find { it.provider == AuthProvider.PHONE }?.providerUserId,
            email = identities.find { it.provider == AuthProvider.EMAIL }?.providerUserId,
            telegramClientChatId = user.telegramClientChatId,
            telegramMasterChatId = user.telegramMasterChatId,
            accountContext = user.accountContext.name,
            createdAt = user.createdAt,
            deletionScheduledAt = if (user.status == UserStatus.PENDING_DELETION)
                user.deletionRequestedAt?.plus(30, ChronoUnit.DAYS) else null,
        )
    }
}
