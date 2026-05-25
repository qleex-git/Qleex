package com.qleex.users.dto

import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Gender
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import java.time.Instant
import java.time.LocalDate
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
    /** V39: self-declared gender. */
    val gender: Gender,
    /** V39: optional self-declared date of birth. Personalisation hint, not a binding age proof. */
    val birthDate: LocalDate?,
    /** V39: timestamp of the binding 18+ self-declaration at registration. Immutable post-set. */
    val ageDeclaredAt: Instant?,
    /**
     * V67: per-account UI state (dismissals, preferences). Server-side allowlist
     * documented in UiStateValidator. Map keys are camelCase; values are scalar
     * (string / null / boolean). Forward-compatible — new keys land here before
     * the FE knows about them, so the FE Zod parser uses `.passthrough()`.
     */
    val uiState: Map<String, Any?>,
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
            gender = user.gender,
            birthDate = user.birthDate,
            ageDeclaredAt = user.ageDeclaredAt,
            uiState = user.uiState,
        )
    }
}
