package com.qlee.users.dto

import com.qlee.users.entity.User
import com.qlee.users.enums.Role
import com.qlee.users.enums.UserStatus
import java.time.Instant
import java.util.UUID

data class UserDto(
    val id: UUID,
    val role: Role,
    val status: UserStatus,
    val createdAt: Instant,
) {
    companion object {
        fun from(user: User) = UserDto(
            id = user.id!!,
            role = user.role,
            status = user.status,
            createdAt = user.createdAt,
        )
    }
}
