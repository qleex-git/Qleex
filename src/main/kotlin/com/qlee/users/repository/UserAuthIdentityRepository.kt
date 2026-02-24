package com.qlee.users.repository

import com.qlee.users.entity.UserAuthIdentity
import com.qlee.users.enums.AuthProvider
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface UserAuthIdentityRepository : JpaRepository<UserAuthIdentity, UUID> {
    fun findByProviderAndProviderUserId(provider: AuthProvider, providerUserId: String): UserAuthIdentity?
    fun findAllByUserId(userId: UUID): List<UserAuthIdentity>
    fun findAllByProviderUserIdContainingIgnoreCase(q: String): List<UserAuthIdentity>
}
