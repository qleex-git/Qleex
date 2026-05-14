package com.qleex.users.repository

import com.qleex.auth.AccountContext
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface UserAuthIdentityRepository : JpaRepository<UserAuthIdentity, UUID> {
    fun findByProviderAndProviderUserId(provider: AuthProvider, providerUserId: String): UserAuthIdentity?
    fun findByProviderAndProviderUserIdAndAccountContext(
        provider: AuthProvider, providerUserId: String, accountContext: AccountContext
    ): UserAuthIdentity?
    fun findAllByUserId(userId: UUID): List<UserAuthIdentity>
    fun deleteAllByUserId(userId: UUID)
    fun findAllByProviderUserIdContainingIgnoreCase(q: String): List<UserAuthIdentity>
    fun findAllByUserIdIn(userIds: Collection<UUID>): List<UserAuthIdentity>
    fun findTop200ByProviderUserIdContainingIgnoreCaseOrderByCreatedAtDesc(q: String): List<UserAuthIdentity>
    fun existsByUserIdAndProviderAndAccountContext(userId: UUID, provider: AuthProvider, accountContext: AccountContext): Boolean

    // Booking-create email-required guard hot path (PR-6). Single SQL hit instead of
    // findAllByUserId(...).firstOrNull { provider == EMAIL && verified } — avoids
    // dragging every PHONE / TELEGRAM / GOOGLE identity into memory on every cache
    // miss for users with multiple bound providers.
    fun findFirstByUserIdAndProviderAndVerifiedTrue(userId: UUID, provider: AuthProvider): UserAuthIdentity?
}
