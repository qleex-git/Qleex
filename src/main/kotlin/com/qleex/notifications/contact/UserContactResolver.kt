package com.qleex.notifications.contact

import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class UserContactResolver(
    private val identityRepository: UserAuthIdentityRepository,
) {
    data class ContactInfo(
        val email: String?,
        val phone: String?,
    )

    fun resolveVerifiedContacts(userId: UUID): ContactInfo {
        val identities = identityRepository.findAllByUserId(userId)
        val emailIdentity = identities.firstOrNull { it.provider == AuthProvider.EMAIL && it.verified }
        val phoneIdentity = identities.firstOrNull { it.provider == AuthProvider.PHONE && it.verified }
        return ContactInfo(
            email = emailIdentity?.providerUserId?.trim()?.lowercase(),
            phone = phoneIdentity?.providerUserId?.trim(),
        )
    }
}
