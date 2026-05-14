package com.qleex.notifications.transport

import com.qleex.notifications.content.EmailTemplateRenderer
import java.util.UUID

/**
 * Single point of contact between the rendering layer and the chosen email transport.
 * One implementation per transport (`YandexPostboxEmailProvider` for prod;
 * `MockEmailProvider` for dev / test / e2e). Adding a second prod provider — for example a
 * Russian-mailbox-friendly fallback like UniSender — is one new class implementing this.
 *
 * The `send()` contract:
 *  - Synchronous from the caller's perspective. Resilience4j retries / circuit-breaker live
 *    inside the implementation, not at the call site.
 *  - Returns an [EmailSendResult]; never throws. Caller decides what to do with non-SENT
 *    statuses (typically: persist on `NotificationDelivery` and let the existing
 *    `NotificationDeliveryRetryProcessor` handle TRANSIENT replays).
 *  - Implementations must call [OutgoingEmail.requireCompleteHeaders] on the input as the very
 *    first thing — invariant 3 of the email plan. A missing header is a programming error,
 *    not user data, so fail-fast behaviour is correct.
 */
interface EmailProvider {
    fun send(email: OutgoingEmail): EmailSendResult
}

/**
 * Privacy-gated tracking selector. The two values map to two distinct Postbox configuration
 * sets in Terraform — a refactor cannot accidentally enable tracking for an opted-out user
 * because the Postbox-side config decides what events are emitted, not a per-message flag.
 *
 * Choice rule (`BookingEmailSmsNotificationHandler`):
 *  - `ConsentService.hasConsent(userId, ANALYTICS) == true`  → `TRANSACTIONAL_TRACKED`
 *  - else                                                    → `TRANSACTIONAL_UNTRACKED`
 *
 * Marketing-stream config sets (e.g. `BROADCAST_TRACKED`) land in a follow-up PR alongside the
 * `news.qleex.com` subdomain identity.
 */
enum class ConfigurationSet(val postboxName: String) {
    TRANSACTIONAL_TRACKED("transactional-tracked"),
    TRANSACTIONAL_UNTRACKED("transactional-untracked"),
}

/**
 * Send-status taxonomy. The provider implementation maps every Postbox / SES error code to one
 * of these — anything unmapped lands in `TRANSIENT` and is alerted on via the metrics layer.
 *
 *  - `SENT`                  Provider acknowledged the message. The rest of the journey is on
 *                            the recipient mail server + Postbox; webhook events report further
 *                            outcomes (Delivery / Bounce / Complaint).
 *  - `REJECTED_VALIDATION`   Permanent client error: malformed request / unverified sender /
 *                            invalid recipient address. Don't retry; surface to operator.
 *  - `REJECTED_SUPPRESSED`   Recipient is on the Postbox account-level suppression list (prior
 *                            hard bounce or spam complaint). Don't retry; the user can be
 *                            unsuppressed via the admin endpoint.
 *  - `RATE_LIMITED`          Postbox throttled this send. Resilience4j will retry once with
 *                            backoff before bubbling up.
 *  - `TRANSIENT`             5xx, IO, timeout — Resilience4j retries up to three times; after
 *                            that we persist as PENDING for the existing retry processor to
 *                            replay.
 *  - `PERMANENT_PROVIDER`    Configuration drift on our side (config-set missing, sender
 *                            identity unverified, IAM token expired). Don't retry; alert ops.
 */
enum class SendStatus {
    SENT,
    REJECTED_VALIDATION,
    REJECTED_SUPPRESSED,
    RATE_LIMITED,
    TRANSIENT,
    PERMANENT_PROVIDER,
}

/**
 * Envelope handed to [EmailProvider.send]. Built by [com.qleex.notifications.delivery.EmailDeliveryService]
 * from the renderer's [com.qleex.notifications.content.EmailContent] plus call-site context
 * (recipient, from/replyTo, deliveryId, consent flags).
 *
 * `requireCompleteHeaders()` is the runtime guard for invariant 3: every outbound message must
 * carry the eight compliance headers populated by [EmailTemplateRenderer]. The provider calls
 * it on the way in; tests assert it on every (template × locale × role) combination.
 */
data class OutgoingEmail(
    val deliveryId: UUID,
    val to: String,
    val from: String,
    val replyTo: String,
    val subject: String,
    val htmlBody: String,
    val plainBody: String,
    val headers: Map<String, String>,
    val tags: Map<String, String>,
    val configurationSet: ConfigurationSet,
    /**
     * PR-19 — optional file attachments (e.g. .ics calendar invites for
     * booking-confirmed emails per plan §8.7). Empty by default so existing
     * call sites that don't construct attachments stay binary-compatible.
     * The [PostboxRawMessageBuilder] switches the MIME body wrapping to
     * `multipart/mixed { multipart/alternative {plain, html}, attachments... }`
     * when this list is non-empty; falls back to the single-tier
     * `multipart/alternative` when empty.
     *
     * Attachments count against the Postbox 10 MB raw-message cap. The
     * raw-message builder enforces the cap; callers should keep individual
     * attachments small (a typical .ics is < 1 KB).
     */
    val attachments: List<EmailAttachment> = emptyList(),
) {
    init {
        // RFC 5322 header injection guard. JavaMail's setRecipients() doesn't
        // throw on a CRLF in the address — it lets the bytes through, and
        // `MimeMessage.writeTo` happily serialises a header continuation that
        // closes the To: header and opens a new attacker-controlled one (e.g.
        // BCC: hijack@evil.com). `to` and `subject` enter MIME headers
        // verbatim, so they need explicit screening. `from` and `replyTo`
        // come from PostboxProperties (operator-controlled, not user input)
        // and are validated indirectly by the property loader; left as-is.
        // Phase 4-5 review (security-reviewer HIGH).
        require(!to.contains('\r') && !to.contains('\n')) {
            "OutgoingEmail.to contains CRLF — potential header injection (deliveryId=$deliveryId)"
        }
        require(!subject.contains('\r') && !subject.contains('\n')) {
            "OutgoingEmail.subject contains CRLF — potential header injection (deliveryId=$deliveryId)"
        }
    }

    fun requireCompleteHeaders() {
        val missing = EmailTemplateRenderer.REQUIRED_HEADERS - headers.keys
        check(missing.isEmpty()) {
            "OutgoingEmail (deliveryId=$deliveryId, template=${tags["template"]}) is missing required compliance headers: $missing"
        }
    }
}

/**
 * PR-19 — file attachment for [OutgoingEmail]. Used today for `.ics` calendar
 * invites on booking-confirmed emails (plan §8.7); generalisable to any
 * binary attachment under the Postbox 10 MB raw-message cap.
 *
 *  - `filename` — what the recipient's mail client displays. Avoid spaces
 *    and non-ASCII for cross-client compatibility (RFC 2231 encoding works
 *    on modern clients but legacy Outlook can mangle).
 *  - `contentType` — full MIME type with parameters as needed
 *    (`text/calendar; charset=UTF-8; method=REQUEST` for .ics; the `method`
 *    parameter signals to the recipient client that this is an invite to
 *    accept, not a generic calendar file).
 *  - `bytes` — raw payload. Will be base64-encoded by the MIME builder.
 *  - `inline` — false for download attachments (default); true for
 *    Content-Disposition: inline (e.g. embedded image referenced via cid:).
 *    Only relevant when callers add inline-rendered media; .ics is always
 *    a download attachment.
 */
data class EmailAttachment(
    val filename: String,
    val contentType: String,
    val bytes: ByteArray,
    val inline: Boolean = false,
) {
    init {
        require(filename.isNotBlank()) { "EmailAttachment.filename must not be blank" }
        require(!filename.contains('\r') && !filename.contains('\n')) {
            "EmailAttachment.filename contains CRLF — potential header injection"
        }
        require(contentType.isNotBlank()) { "EmailAttachment.contentType must not be blank" }
        require(bytes.isNotEmpty()) { "EmailAttachment.bytes must not be empty" }
    }

    // Generated equals/hashCode would require array-aware logic; we don't
    // compare these and the JVM-default identity check is fine. Same
    // pattern as EmailTemplateRenderer.RenderInput.
    @Suppress("ArrayInDataClass")
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = System.identityHashCode(this)
}

/**
 * Result of a [EmailProvider.send] call. `providerMessageId` is what the webhook receiver
 * uses to correlate `Bounce` / `Complaint` / `Delivery` / `Open` / `Click` events back to the
 * `NotificationDelivery` row.
 */
data class EmailSendResult(
    val status: SendStatus,
    val providerMessageId: String?,
    val errorCode: String?,
    val errorMessage: String?,
)
