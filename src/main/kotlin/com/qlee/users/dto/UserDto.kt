package com.qlee.users.dto

import com.qlee.users.entity.User
import com.qlee.users.entity.UserAuthIdentity
import com.qlee.users.enums.AuthProvider
import com.qlee.users.enums.Role
import com.qlee.users.enums.UserStatus
import java.time.Instant
import java.util.UUID

data class UserDto(
    val id: UUID,
    val name: String?,
    val role: Role,
    val status: UserStatus,
    val phone: String?,
    val email: String?,
    val telegramChatId: Long?,
    val createdAt: Instant,
) {
    companion object {
        fun from(user: User, identities: List<UserAuthIdentity> = emptyList()) = UserDto(
            id = user.id!!,
            name = user.name,
            role = user.role,
            status = user.status,
            phone = identities.find { it.provider == AuthProvider.PHONE }?.providerUserId,
            email = identities.find { it.provider == AuthProvider.EMAIL }?.providerUserId,
            telegramChatId = user.telegramChatId,
            createdAt = user.createdAt,
        )
    }
}
