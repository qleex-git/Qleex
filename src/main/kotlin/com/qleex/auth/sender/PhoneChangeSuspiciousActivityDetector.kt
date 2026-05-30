package com.qleex.auth.sender

import com.qleex.audit.AuditService
import com.qleex.notifications.email.SuspiciousActivitySignals
import com.qleex.users.entity.User
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration

/**
 * Phone-change account-takeover detectors, extracted verbatim from
 * [PhoneManagementService]. Pure side-effect detectors (audit + counter, never
 * block) for the "credential change → contact swap" takeover signature.
 *
 * Two windows mirror the email surface (plan §9.3):
 *  - password-set → phone-change within [SUSPICIOUS_PHONE_AFTER_PASSWORD_WINDOW]
 *  - new-device-login → phone-change within [SUSPICIOUS_PHONE_AFTER_DEVICE_CHANGE_WINDOW]
 *
 * Behaviour is identical to the pre-extraction private methods; masking now
 * calls [PhoneIdentifierMasker.mask] directly rather than the service alias.
 * [suspiciousActivitySignals] is nullable (fail-open) — when absent the
 * device-change detector skips silently, exactly as before.
 */
class PhoneChangeSuspiciousActivityDetector(
    private val auditService: AuditService,
    private val clock: Clock,
    private val meterRegistry: MeterRegistry? = null,
    private val suspiciousActivitySignals: SuspiciousActivitySignals? = null,
) {
    private val log = LoggerFactory.getLogger(PhoneChangeSuspiciousActivityDetector::class.java)

    /**
     * §9.3 row 1 (phone variant) — fires when the change is requested within
     * [SUSPICIOUS_PHONE_AFTER_PASSWORD_WINDOW] of a successful password set.
     * Side effects only (audit + counter); calling flow proceeds.
     * `user.passwordChangedAt` may be null for accounts created before the
     * tracking column existed or for accounts that never had a password — both
     * skipped silently.
     */
    fun detectAfterPasswordChange(user: User, oldPhone: String, newPhone: String) {
        val passwordChangedAt = user.passwordChangedAt
        if (passwordChangedAt == null) {
            log.debug("suspicious-pattern detector: passwordChangedAt null for userId={}, skipping", user.id)
            return
        }
        val sincePasswordChange = Duration.between(passwordChangedAt, clock.instant())
        if (sincePasswordChange.isNegative || sincePasswordChange > SUSPICIOUS_PHONE_AFTER_PASSWORD_WINDOW) {
            return
        }
        auditService.log(
            action = "SUSPICIOUS_PHONE_CHANGE_AFTER_PASSWORD",
            actorId = user.id,
            entityType = "PHONE",
            entityId = PhoneIdentifierMasker.mask(oldPhone) + " → " + PhoneIdentifierMasker.mask(newPhone),
            metadata = """{"millisSincePasswordChange":${sincePasswordChange.toMillis()}}""",
        )
        meterRegistry?.counter(
            "phone.suspicious_pattern",
            "pattern", "phone_change_after_password",
        )?.increment()
    }

    /**
     * §9.3 row 2 (phone variant) — fires when the change runs within
     * [SUSPICIOUS_PHONE_AFTER_DEVICE_CHANGE_WINDOW] of a successful new-device
     * login. The sequence "new device → change phone" is the same
     * account-takeover signature as the password→phone variant, from a
     * different starting move. Side effects only.
     *
     * Signal source: Redis marker set by
     * [com.qleex.notifications.email.NewDeviceLoginNotifier.notifyIfFirstLogin]
     * via [SuspiciousActivitySignals.markNewDeviceLogin]. Marker absence means
     * "no recent device change OR signals service unavailable" — either way the
     * detector skips silently (fail-open posture).
     */
    fun detectAfterDeviceChange(user: User, oldPhone: String, newPhone: String) {
        val userId = user.id ?: return
        val signals = suspiciousActivitySignals ?: return
        val lastDeviceChange = signals.lastNewDeviceLoginAt(userId) ?: return
        val sinceDeviceChange = Duration.between(lastDeviceChange, clock.instant())
        if (sinceDeviceChange.isNegative || sinceDeviceChange > SUSPICIOUS_PHONE_AFTER_DEVICE_CHANGE_WINDOW) {
            return
        }
        auditService.log(
            action = "SUSPICIOUS_PHONE_CHANGE_AFTER_DEVICE_CHANGE",
            actorId = userId,
            entityType = "PHONE",
            entityId = PhoneIdentifierMasker.mask(oldPhone) + " → " + PhoneIdentifierMasker.mask(newPhone),
            metadata = """{"millisSinceDeviceChange":${sinceDeviceChange.toMillis()}}""",
        )
        meterRegistry?.counter(
            "phone.suspicious_pattern",
            "pattern", "phone_change_after_device_change",
        )?.increment()
    }

    private companion object {
        // Matches plan §9.3 row 1 (5 min) and email surface.
        // Short enough that the attacker's "set password → change phone"
        // sequence falls inside it; long enough that a legitimate
        // self-recovery flow (user notices breach, changes password, then
        // updates phone on the same screen session) also falls inside it.
        // The detector emits for both; ops triages from the audit metadata.
        val SUSPICIOUS_PHONE_AFTER_PASSWORD_WINDOW: Duration = Duration.ofMinutes(5)

        // Matches plan §9.3 row 2 (10 min) and email surface.
        // Wider than the password window because a user who legitimately
        // sets up a new device has more reason to update their phone
        // shortly after (account-recovery clean-up, contact-change
        // alongside device-change). Wider = more false positives accepted
        // in exchange for catching slower attacks where the adversary
        // takes longer to pivot from device-takeover to contact-takeover.
        val SUSPICIOUS_PHONE_AFTER_DEVICE_CHANGE_WINDOW: Duration = Duration.ofMinutes(10)
    }
}
