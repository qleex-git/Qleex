package com.qleex.admin

import com.qleex.audit.AuditEvent
import com.qleex.audit.AuditRepository
import com.qleex.auth.AccountContext
import com.qleex.auth.sender.EmailNormalizer
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * Converges the system to a valid bootstrap-admin state for supplied identifiers.
 *
 * ## Bootstrap invariants (policy)
 *
 * 1. **No silent merge**: phone + email on different users → [BootstrapOutcome.Conflict], zero mutations
 * 2. **No bootstrap onto non-ACTIVE user**: SUSPENDED/BANNED/DELETED/PENDING_DELETION → Conflict
 * 3. **No mutation without audit**: audit and business writes share the same transaction
 * 4. **Bootstrap identities always verified=true**: privileged exception to normal OTP flow
 * 5. **Convergence idempotency**: [BootstrapOutcome.Converged] writes no audit (no restart noise)
 * 6. **All supplied identifiers must be valid**: one invalid → [BootstrapOutcome.InvalidConfig], no partial apply
 * 7. **Concurrent-safe**: unique constraint catch → re-resolve → typed outcome
 * 8. **Non-unique SUPER_ADMIN**: guarantees at least one known SUPER_ADMIN, not global uniqueness
 */
@Service
class AdminBootstrapService(
    private val userRepository: UserRepository,
    private val identityRepository: UserAuthIdentityRepository,
    private val auditRepository: AuditRepository,
    private val objectMapper: ObjectMapper,
    private val emailVerificationGuard: com.qleex.notifications.email.EmailVerificationGuard,
) {

    @Transactional
    fun seedSuperAdmin(rawPhone: String?, rawEmail: String?): BootstrapOutcome {
        // ── Phase 1: Normalize ──
        val input = normalizeInput(rawPhone, rawEmail)
            ?: return writeAuditAndReturn(
                BootstrapOutcome.InvalidConfig("Both phone and email are blank after normalization"),
            )
        if (input is NormalizeResult.Invalid) return writeAuditAndReturn(input.outcome)

        val normalized = input as NormalizeResult.Valid

        // ── Phase 2: Resolve current state ──
        val state = resolveCurrentState(normalized)

        // ── Phase 3: Assert safe state ──
        assertSafeState(state)?.let { return writeAuditAndReturn(it) }

        // ── Phase 4: Converge ──
        return try {
            converge(normalized, state)
        } catch (_: DataIntegrityViolationException) {
            handleConcurrentRace(normalized)
        }
    }

    // ─── Phase 1: Normalization ───

    private sealed class NormalizeResult {
        data class Valid(val phone: String?, val email: String?) : NormalizeResult()
        data class Invalid(val outcome: BootstrapOutcome.InvalidConfig) : NormalizeResult()
    }

    private fun normalizeInput(rawPhone: String?, rawEmail: String?): NormalizeResult? {
        val phone = rawPhone?.trim()?.takeIf { it.isNotBlank() }
        val email = rawEmail?.trim()?.takeIf { it.isNotBlank() }
        if (phone == null && email == null) return null

        val normalizedPhone = phone?.let {
            try {
                PhoneNormalizer.normalize(it)
            } catch (_: BusinessRuleException) {
                return NormalizeResult.Invalid(
                    BootstrapOutcome.InvalidConfig("Invalid phone format: '$it'"),
                )
            }
        }
        val normalizedEmail = email?.let {
            try {
                EmailNormalizer.normalize(it)
            } catch (_: BusinessRuleException) {
                return NormalizeResult.Invalid(
                    BootstrapOutcome.InvalidConfig("Invalid email format: '$it'"),
                )
            }
        }
        return NormalizeResult.Valid(normalizedPhone, normalizedEmail)
    }

    // ─── Phase 2: State resolution ───

    private data class ResolvedState(
        val phoneIdentity: UserAuthIdentity?,
        val emailIdentity: UserAuthIdentity?,
        val targetUser: User?,
        val phoneOk: Boolean,
        val emailOk: Boolean,
    )

    private fun resolveCurrentState(input: NormalizeResult.Valid): ResolvedState {
        val phoneIdentity = input.phone?.let {
            identityRepository.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.PHONE, it, AccountContext.CLIENT,
            )
        }
        val emailIdentity = input.email?.let {
            identityRepository.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.EMAIL, it, AccountContext.CLIENT,
            )
        }
        return ResolvedState(
            phoneIdentity = phoneIdentity,
            emailIdentity = emailIdentity,
            targetUser = phoneIdentity?.user ?: emailIdentity?.user,
            phoneOk = input.phone == null || phoneIdentity != null,
            emailOk = input.email == null || emailIdentity != null,
        )
    }

    // ─── Phase 3: Invariant checks ───

    private fun assertSafeState(state: ResolvedState): BootstrapOutcome? {
        // Invariant 1: split-user conflict
        if (state.phoneIdentity != null && state.emailIdentity != null &&
            state.phoneIdentity.user.id != state.emailIdentity.user.id
        ) {
            return BootstrapOutcome.Conflict(
                "Phone identity belongs to user ${state.phoneIdentity.user.id}, " +
                    "email identity belongs to user ${state.emailIdentity.user.id}. " +
                    "Cannot merge — manual resolution required.",
            )
        }

        // Invariant 2: non-ACTIVE user
        val user = state.targetUser
        if (user != null && user.status != UserStatus.ACTIVE) {
            return BootstrapOutcome.Conflict(
                "User ${user.id} has status ${user.status}. " +
                    "Cannot bootstrap admin on non-ACTIVE user.",
            )
        }

        return null
    }

    // ─── Phase 4: Convergence ───

    private fun converge(input: NormalizeResult.Valid, state: ResolvedState): BootstrapOutcome {
        // Already fully converged? No mutations, no audit.
        if (state.phoneOk && state.emailOk && state.targetUser != null &&
            state.targetUser.role == Role.SUPER_ADMIN && isFullyVerified(state)
        ) {
            return BootstrapOutcome.Converged(state.targetUser.id!!)
        }

        val outcome: BootstrapOutcome
        val user: User

        if (state.targetUser == null) {
            user = userRepository.save(
                User(
                    role = Role.SUPER_ADMIN,
                    accountContext = AccountContext.CLIENT,
                    name = "Admin",
                ),
            )
            outcome = BootstrapOutcome.Created(user.id!!)
        } else {
            when {
                state.targetUser.role != Role.SUPER_ADMIN -> {
                    val previousRole = state.targetUser.role
                    userRepository.updateRole(state.targetUser.id!!, Role.SUPER_ADMIN)
                    // user.role is val — managed entity is stale after @Modifying query.
                    // We capture previousRole above and do not read user.role after this point.
                    user = state.targetUser
                    outcome = BootstrapOutcome.Upgraded(user.id!!, previousRole)
                }
                !state.phoneOk || !state.emailOk -> {
                    user = state.targetUser
                    val missing = if (!state.phoneOk) AuthProvider.PHONE else AuthProvider.EMAIL
                    outcome = BootstrapOutcome.LinkedIdentity(user.id!!, missing)
                }
                else -> {
                    // Role OK, identities present, but verified=false on some → mutate below
                    user = state.targetUser
                    val unverified = when {
                        state.phoneIdentity?.verified == false -> AuthProvider.PHONE
                        else -> AuthProvider.EMAIL
                    }
                    outcome = BootstrapOutcome.LinkedIdentity(user.id!!, unverified)
                }
            }
        }

        // Create missing identities
        createMissingIdentities(input, state, user)

        // Ensure all identities verified (Invariant 4)
        ensureVerified(state.phoneIdentity, state.emailIdentity)

        // Drop the booking-guard cache for this user — bootstrap may have just
        // attached or verified an EMAIL identity, and the guard's 60s cache
        // would otherwise reject the user's first booking attempt with a stale
        // "no email" verdict. user.id is non-null at this point (we just
        // upserted via userRepository above and assigned outcome).
        user.id?.let { emailVerificationGuard.invalidate(it) }

        // Synchronous audit in same transaction (Invariant 3)
        return writeAuditAndReturn(outcome, user.id, input.phone, input.email)
    }

    // ─── Phase 5: Concurrent race recovery ───

    private fun handleConcurrentRace(input: NormalizeResult.Valid): BootstrapOutcome {
        logger.warn("[BOOTSTRAP] Concurrent race detected, re-resolving state")
        val reState = resolveCurrentState(input)

        // Check invariants first — split-user or non-ACTIVE must be caught before "converged" check
        assertSafeState(reState)?.let { return writeAuditAndReturn(it) }

        if (reState.phoneOk && reState.emailOk && reState.targetUser != null &&
            reState.targetUser.role == Role.SUPER_ADMIN
        ) {
            return BootstrapOutcome.Converged(reState.targetUser.id!!)
        }

        return writeAuditAndReturn(
            BootstrapOutcome.Conflict(
                "Concurrent bootstrap race resulted in incomplete state. " +
                    "Manual verification required.",
            ),
        )
    }

    // ─── Helpers ───

    private fun createMissingIdentities(
        input: NormalizeResult.Valid,
        state: ResolvedState,
        user: User,
    ) {
        if (input.phone != null && state.phoneIdentity == null) {
            identityRepository.save(
                UserAuthIdentity(
                    user = user,
                    provider = AuthProvider.PHONE,
                    providerUserId = input.phone,
                    verified = true,
                    accountContext = AccountContext.CLIENT,
                ),
            )
        }
        if (input.email != null && state.emailIdentity == null) {
            identityRepository.save(
                UserAuthIdentity(
                    user = user,
                    provider = AuthProvider.EMAIL,
                    providerUserId = input.email,
                    verified = true,
                    accountContext = AccountContext.CLIENT,
                ),
            )
        }
    }

    private fun ensureVerified(vararg identities: UserAuthIdentity?) {
        // Audit-2026-05-09 (DB-reviewer follow-up): UserRepository.updateRole now
        // uses @Modifying(clearAutomatically = true) — the L1 cache is wiped
        // after the bulk UPDATE, leaving every identity entity in this session
        // detached. A bare `it.verified = true` on a detached entity never
        // reaches the DB (no dirty-check, no flush), so the mutation was
        // silently lost. Explicit save() re-attaches and persists. Affects
        // exactly one path: existing user with role!=SUPER_ADMIN AND identities
        // with verified=false — bootstrap upgrades the role then must verify
        // identities (Invariant 4). Pre-fix, Invariant 4 was a no-op when
        // role bump happened first.
        identities.filterNotNull().filter { !it.verified }.forEach {
            it.verified = true
            identityRepository.save(it)
        }
    }

    private fun isFullyVerified(state: ResolvedState): Boolean =
        (state.phoneIdentity?.verified ?: true) && (state.emailIdentity?.verified ?: true)

    private fun writeAuditAndReturn(
        outcome: BootstrapOutcome,
        userId: UUID? = null,
        phone: String? = null,
        email: String? = null,
    ): BootstrapOutcome {
        if (!outcome.requiresAudit) return outcome

        val metadata = AdminSeedAuditMetadata(
            outcome = outcome::class.simpleName!!,
            phone = phone?.let(::maskPhone),
            email = email?.let(::maskEmail),
            previousRole = (outcome as? BootstrapOutcome.Upgraded)?.previousRole?.name,
            provider = (outcome as? BootstrapOutcome.LinkedIdentity)?.provider?.name,
            reason = when (outcome) {
                is BootstrapOutcome.Conflict -> outcome.reason
                is BootstrapOutcome.InvalidConfig -> outcome.reason
                else -> null
            },
        )

        auditRepository.save(
            AuditEvent(
                action = outcome.auditAction,
                actorId = null,
                entityType = "User",
                entityId = userId?.toString(),
                metadata = objectMapper.writeValueAsString(metadata),
                reason = "Automated admin bootstrap on application startup",
            ),
        )
        return outcome
    }

    // Matches AuthService.maskIdentifier — audit log must not leak enough digits to
    // correlate back to a known MSISDN (take(4)+takeLast(2) exposed 6 of 11 digits).
    private fun maskPhone(phone: String): String =
        if (phone.length >= 2) phone.take(2) + "***" else "***"

    private fun maskEmail(email: String): String {
        val parts = email.split("@")
        return if (parts.size == 2) parts[0].take(2) + "***@" + parts[1] else "***"
    }

    companion object {
        private val logger = LoggerFactory.getLogger(AdminBootstrapService::class.java)
    }
}
