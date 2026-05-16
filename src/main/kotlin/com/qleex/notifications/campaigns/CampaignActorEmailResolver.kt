package com.qleex.notifications.campaigns

import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.stereotype.Component

/**
 * PR-§11.5 — translates an authenticated [User] into the verified email
 * stored on [com.qleex.users.entity.UserAuthIdentity]. The campaign service
 * snapshots this string into `email_campaigns.created_by_email_snapshot`
 * so the audit trail survives FK SET NULL on admin departure.
 *
 * Lives as a dedicated bean (not inlined into the controller) because
 * ArchUnit forbids controllers depending on `..repository..`.
 */
@Component
class CampaignActorEmailResolver(
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
) {
    fun resolve(actor: User): String {
        val actorId = actor.id ?: error("Authenticated actor without id")
        val identity = userAuthIdentityRepository
            .findFirstByUserIdAndProviderAndVerifiedTrue(actorId, AuthProvider.EMAIL)
            ?: error(
                "Admin $actorId has no verified EMAIL identity — required for campaign creator " +
                    "snapshot (PR-§11.5 createdByEmailSnapshot). Ensure all admins are linked to " +
                    "an email provider via /auth/email flow.",
            )
        return identity.providerUserId
    }
}
