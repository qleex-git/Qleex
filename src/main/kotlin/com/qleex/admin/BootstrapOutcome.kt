package com.qleex.admin

import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import java.util.UUID

/**
 * Every variant is reachable from [AdminBootstrapService.seedSuperAdmin].
 * No dead variants — [AdminSeeder] gates on `enabled` before calling the service.
 */
sealed class BootstrapOutcome {
    /** System already in desired state — no mutations, no audit write */
    data class Converged(val userId: UUID) : BootstrapOutcome()

    /** New user created with SUPER_ADMIN role + identities */
    data class Created(val userId: UUID) : BootstrapOutcome()

    /** Existing user upgraded to SUPER_ADMIN */
    data class Upgraded(val userId: UUID, val previousRole: Role) : BootstrapOutcome()

    /**
     * Missing identity linked to existing admin user.
     * NOTE: may also flip verified=true on pre-existing identities.
     */
    data class LinkedIdentity(val userId: UUID, val provider: AuthProvider) : BootstrapOutcome()

    /** Identities belong to different users — manual resolution required */
    data class Conflict(val reason: String) : BootstrapOutcome()

    /** Phone/email format invalid after normalization */
    data class InvalidConfig(val reason: String) : BootstrapOutcome()

    /** Whether this outcome should be written to audit_events */
    val requiresAudit: Boolean get() = this !is Converged

    val auditAction: String
        get() = "ADMIN_SEED_${
            when (this) {
                is Converged -> "CONVERGED"
                is Created -> "CREATED"
                is Upgraded -> "UPGRADED"
                is LinkedIdentity -> "LINKED"
                is Conflict -> "CONFLICT"
                is InvalidConfig -> "INVALID_CONFIG"
            }
        }"
}
