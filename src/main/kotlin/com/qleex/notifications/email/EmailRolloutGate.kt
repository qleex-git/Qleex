package com.qleex.notifications.email

import com.qleex.users.entity.User
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32

/**
 * Decides whether a given user is **inside** the cohort gated by an email-required
 * feature flag (`required-for-booking`, `required-for-payment`, … any future flag
 * with the same fractional-rollout shape).
 *
 * Decision tree (short-circuiting):
 *  1. Master switch `enabled=false` → never in cohort (always allow without email).
 *  2. User on `denylist` → never in cohort (VIP escape valve, regardless of any other rule).
 *  3. `rolloutPercent` < 100 AND user-id hash bucket ≥ rolloutPercent → not in cohort.
 *  4. `allowlistRoles` non-empty AND user.role ∉ list → not in cohort.
 *  5. `allowlistCities` non-empty AND user.city ∉ list → not in cohort.
 *  6. Else → in cohort (booking/payment will be blocked unless they have an email).
 *
 * The hash bucket uses CRC32 (fast, non-cryptographic, deterministic across JVMs)
 * over the UUID string. **Stable across deploys** — same user-id always falls in the
 * same bucket, so a user inside cohort at 25% stays inside cohort when rollout flips
 * to 50%. Only when rolloutPercent decreases does a user fall back out, which is the
 * intended rollback semantics.
 *
 * Not Spring `@Service` because the decision is pure — the bean exists only so the
 * properties are wired by ConfigurationPropertiesScan and tests can construct it.
 */
@Component
class EmailRolloutGate {
    private val log = LoggerFactory.getLogger(EmailRolloutGate::class.java)
    private val cityFootgunWarned = AtomicBoolean(false)

    /**
     * @return true if `user` falls inside the cohort that must satisfy the email
     *         requirement. Caller (booking-create / payment-create) checks
     *         `hasVerifiedEmail` AFTER this returns true.
     */
    fun isInCohort(user: User, props: EmailRequiredForBookingProperties): Boolean {
        val userId = user.id ?: return false // unsaved user — never in cohort
        return decide(
            userId = userId,
            userRole = user.role,
            userCity = userCity(user),
            enabled = props.enabled,
            rolloutPercent = props.rolloutPercent,
            allowlistRoles = props.allowlistRoles,
            allowlistCities = props.allowlistCities,
            denylistUserIds = props.denylistUserIds,
        )
    }

    fun isInCohort(user: User, props: EmailRequiredForPaymentProperties): Boolean {
        val userId = user.id ?: return false
        return decide(
            userId = userId,
            userRole = user.role,
            userCity = userCity(user),
            enabled = props.enabled,
            rolloutPercent = props.rolloutPercent,
            allowlistRoles = props.allowlistRoles,
            allowlistCities = props.allowlistCities,
            denylistUserIds = props.denylistUserIds,
        )
    }

    private fun decide(
        userId: UUID,
        userRole: com.qleex.users.enums.Role,
        userCity: String?,
        enabled: Boolean,
        rolloutPercent: Int,
        allowlistRoles: List<com.qleex.users.enums.Role>,
        allowlistCities: List<String>,
        denylistUserIds: Set<UUID>,
    ): Boolean {
        if (!enabled) return false
        if (userId in denylistUserIds) return false  // O(1) — Set, not List
        if (rolloutPercent <= 0) return false
        if (rolloutPercent < FULL_ROLLOUT && bucketOf(userId) >= rolloutPercent) return false
        if (allowlistRoles.isNotEmpty() && userRole !in allowlistRoles) return false
        if (allowlistCities.isNotEmpty()) {
            // Footgun guard — until User schema gains a city field, userCity always
            // returns null and a non-empty allowlist excludes everyone. Warn once at
            // first hit so the operator notices their rollout doing nothing.
            if (cityFootgunWarned.compareAndSet(false, true)) {
                log.warn(
                    "EmailRolloutGate.allowlistCities is non-empty (size={}) but User entity has no city field; " +
                        "this excludes ALL users from the cohort. Either leave allowlistCities empty or wait for the " +
                        "User.city schema before configuring this property. See EmailRequiredForBookingProperties KDoc.",
                    allowlistCities.size,
                )
            }
            val city = userCity?.lowercase() ?: return false
            // Case-insensitive membership without per-call allocation of a normalised list.
            if (allowlistCities.none { it.equals(city, ignoreCase = true) }) return false
        }
        return true
    }

    /**
     * Bucket = CRC32(uuid-string) mod 100. Deterministic per user-id; stable across
     * deploys/restarts; uniform-enough for cohort gating (CRC32 was designed for
     * detecting transmission errors but its distribution properties are perfectly
     * adequate for non-cryptographic load-shedding).
     */
    internal fun bucketOf(userId: UUID): Int {
        val crc = CRC32().apply { update(userId.toString().toByteArray()) }
        // Long → Int conversion: CRC32.value fits in Int via & 0xFFFFFFFFL → mod 100 stays positive.
        return (crc.value % FULL_ROLLOUT.toLong()).toInt()
    }

    private fun userCity(user: User): String? {
        // Most users have city via their last booking / saved address. Reading that
        // requires a repo lookup which would defeat the cache hot-path of the booking
        // gate. For now, this implementation reads from a future User.city field if
        // present (placeholder). The current User entity exposes no city; this method
        // returns null so allowlistCities=[] (default) is a no-op and city-narrowing
        // becomes a feature only after the User schema gains a city column.
        return null
    }

    private companion object {
        const val FULL_ROLLOUT = 100
    }
}
