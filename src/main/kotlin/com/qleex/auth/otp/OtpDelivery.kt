package com.qleex.auth.otp

import com.qleex.auth.sender.SenderException
import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.enums.FailureClass
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("com.qleex.auth.otp.OtpDelivery")

/**
 * Issues an OTP and hands it to [deliver]. If delivery throws, the issued row is
 * discarded and the delivery error is rethrown.
 *
 * [OtpCodeService.generate] commits in its own REQUIRES_NEW transaction, so a row
 * whose code never reached the user would otherwise survive — its 60s cooldown and
 * its slot in the 3-per-10-min window lock the user out of asking again for a code
 * they never received (the "500 then 409" users saw on phone OTP). Every issuing
 * path must go through here rather than pairing `generate` with a send by hand.
 *
 * An extension, not a member: a call from inside [OtpCodeService] would bypass the
 * transactional proxy, and `generate` would silently lose REQUIRES_NEW.
 */
fun <T> OtpCodeService.issueAndDeliver(identifier: String, type: OtpType, deliver: (OtpIssue) -> T): T {
    val issue = generate(identifier, type)
    return try {
        deliver(issue)
    } catch (e: Exception) {
        // Best-effort: a failed rollback must not mask the original delivery error.
        runCatching { discard(issue.otpId) }.onFailure {
            log.warn("Failed to roll back OTP {} after delivery failure: {}", issue.otpId, it.message)
        }
        throw e
    }
}

/**
 * Turns a failed OTP email send into a [SenderException] (→ 503 "попробуйте позже")
 * when a retry can help — a provider-side outage or throttle. The email pipeline
 * reports those as a returned [DeliveryResult.Failed], not a throw, so without this
 * the user saw "code sent", got nothing, and was locked out by the cooldown.
 *
 * Recipient-side failures (suppression list, invalid address, kill-switched
 * template) stay a silent success on purpose: a retry cannot fix them, and a
 * distinct response would let a caller probe the state of someone else's address.
 */
fun DeliveryResult.requireSentIfRetryable(): DeliveryResult {
    if (this is DeliveryResult.Failed && failureClass in RETRYABLE_FAILURES) {
        throw SenderException(provider = "postbox", errorCode = failureClass.name, message = message)
    }
    return this
}

private val RETRYABLE_FAILURES = setOf(FailureClass.TRANSIENT, FailureClass.RATE_LIMITED)
