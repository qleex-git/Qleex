package com.qleex.notifications.email

import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.response.ErrorCode
import com.qleex.notifications.EmailSuppressionService
import com.qleex.notifications.content.LegalProperties
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.Optional
import java.util.UUID

/**
 * Hot-path gate that fronts every booking-create call: when the
 * `app.email.required-for-booking` flag puts the user inside the cohort,
 * checks they have a verified, non-suppressed email.
 *
 * Defaults are no-op: with `enabled=false` (PR-6 ship state) [requireForBooking]
 * returns immediately without touching the DB. PR-9 flips the flag in production
 * via fractional rollout (5 % → 25 % → 50 % → 100 %) — see plan §14.2.
 *
 * Caching: identity lookup is cached for 60 s per user-id via Caffeine. The
 * suppression check is **not** cached — it's already a sub-ms PK lookup and a
 * webhook moving an address onto the suppression list must reflect on the next
 * booking-create attempt without waiting for TTL expiry. Cache invalidation
 * entry points are called from [EmailManagementService] after each identity
 * mutation (verifyAdd, confirmChange, executeRevert) so a user's first booking
 * after adding an email succeeds immediately.
 *
 * Throws [BusinessRuleException] with [ErrorCode.EMAIL_REQUIRED_FOR_BOOKING] +
 * `details` carrying the CTA payload. The frontend reads
 * `details.action == "ADD_EMAIL"` + `details.addEmailUrl` to deep-link to the
 * add-email modal instead of hard-coding URLs in client code (per plan §1.2).
 * Two distinct `details.reason` values:
 *  - `MISSING` — user has no verified email at all.
 *  - `SUPPRESSED` — user has a verified email but it's on the suppression list
 *    (hard bounce / complaint). Booking proceeding would silently skip the
 *    confirmation send + 54-ФЗ receipt — block instead, force a re-add to a
 *    different address.
 */
@Service
class EmailVerificationGuard(
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val emailSuppressionService: EmailSuppressionService,
    private val emailRolloutGate: EmailRolloutGate,
    private val requiredForBookingProperties: EmailRequiredForBookingProperties,
    private val appUrlProperties: AppUrlProperties,
    private val legalProperties: LegalProperties,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(EmailVerificationGuard::class.java)

    /**
     * userId → Optional<verifiedEmail>. `Optional.empty()` is a real cached value
     * meaning "we looked, no verified EMAIL identity exists" — distinct from a
     * cache miss. Storing the absence prevents the booking-create hot path from
     * re-querying the identity table on every retry of a phone-only user
     * hammering the endpoint from a misbehaving client.
     *
     * Sizing: 100k max entries × ~64 bytes/entry ≈ 6 MB ceiling. Well below the
     * JVM heap floor; oldest entries fall out first via Caffeine's size-based
     * eviction when the cap hits.
     */
    private val cache: Cache<UUID, Optional<String>> = Caffeine.newBuilder()
        .expireAfterWrite(Duration.ofSeconds(CACHE_TTL_SECONDS))
        .maximumSize(CACHE_MAX_ENTRIES)
        .recordStats()
        .build()

    /**
     * Booking-create entry point. Short-circuits when the user is not in the
     * fractional-rollout cohort (most cases until PR-9 flips the flag wider).
     * Throws when the user IS in cohort but lacks a verified, non-suppressed
     * email — that throw becomes HTTP 409 with the CTA payload via the global
     * BusinessRuleException handler.
     */
    fun requireForBooking(user: User) {
        if (!emailRolloutGate.isInCohort(user, requiredForBookingProperties)) {
            return
        }
        // unsaved-user defence — caller guards against this earlier, but the gate
        // returning false on a null id would silently skip the requirement, which
        // is unsafe. Treat as MISSING so the user lands in the add-email flow.
        val userId = user.id
        if (userId == null) {
            recordOutcome("missing")
            throw BusinessRuleException(
                "Для подтверждения брони и чека добавьте email",
                ErrorCode.EMAIL_REQUIRED_FOR_BOOKING,
                details = ctaPayload(reason = "MISSING"),
            )
        }
        val verifiedEmail = getVerifiedEmail(userId)
        if (verifiedEmail == null) {
            recordOutcome("missing")
            throw BusinessRuleException(
                "Для подтверждения брони и чека добавьте email",
                ErrorCode.EMAIL_REQUIRED_FOR_BOOKING,
                details = ctaPayload(reason = "MISSING"),
            )
        }
        if (emailSuppressionService.isSuppressed(verifiedEmail)) {
            recordOutcome("suppressed")
            throw BusinessRuleException(
                "Ваш email больше не принимает письма — добавьте другой адрес",
                ErrorCode.EMAIL_REQUIRED_FOR_BOOKING,
                details = ctaPayload(reason = "SUPPRESSED"),
            )
        }
        recordOutcome("ok")
    }

    /**
     * Cache-fronted lookup. Visible for [EmailManagementService] tests + future
     * payment guard. Returns null when the user has no verified EMAIL identity
     * (the cached `Optional.empty()` collapses back to null at this boundary).
     */
    fun getVerifiedEmail(userId: UUID): String? =
        cache.get(userId) { id ->
            val identity = userAuthIdentityRepository.findFirstByUserIdAndProviderAndVerifiedTrue(
                userId = id, provider = AuthProvider.EMAIL,
            )
            Optional.ofNullable(identity?.providerUserId)
        }.orElse(null)

    /**
     * Drop the cache entry for a user. Called from [EmailManagementService] after
     * every identity mutation so a post-add / post-change / post-revert booking
     * sees the new state immediately instead of waiting up to 60 s for TTL expiry.
     */
    fun invalidate(userId: UUID) {
        cache.invalidate(userId)
    }

    private fun ctaPayload(reason: String): Map<String, String> = mapOf(
        "action" to "ADD_EMAIL",
        "reason" to reason,
        "addEmailUrl" to appUrlProperties.clientUrl(ADD_EMAIL_PATH),
        "supportEmail" to legalProperties.supportEmail,
    )

    private fun recordOutcome(outcome: String) {
        meterRegistry.counter(
            "email.verification.guard",
            "surface", "booking",
            "outcome", outcome,
        ).increment()
    }

    companion object {
        const val CACHE_TTL_SECONDS = 60L
        const val CACHE_MAX_ENTRIES = 100_000L
        const val ADD_EMAIL_PATH = "/profile/email/add"
    }
}
