package com.qleex.notifications.transport.postbox

import com.qleex.notifications.transport.OutgoingEmail
import jakarta.activation.DataHandler
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.util.ByteArrayDataSource
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.io.ByteArrayOutputStream
import java.util.Properties

/**
 * Serialises an [OutgoingEmail] into raw RFC 5322 / 5321 MIME bytes that the SES v2
 * `RawMessage` field expects. Two reasons we do this ourselves rather than letting SES build
 * the message from `Destination` + `Content`:
 *  1. Pass the eight compliance headers through verbatim (`List-Unsubscribe`,
 *     `List-Unsubscribe-Post`, `Auto-Submitted`, `X-Auto-Response-Suppress`, `Precedence`,
 *     `Message-ID`, `X-Qleex-Template`, `X-Qleex-Locale`). The `SendEmailRequest.Content`
 *     surface either drops or rewrites custom headers; `RawMessage` carries them as-is.
 *  2. Set our own deterministic `Message-ID` so Postbox webhook events correlate against the
 *     `notification_delivery.providerMessageId` row even if Postbox's own MessageId column
 *     drifts between SES SDK versions.
 *
 * Body is `multipart/alternative` with **plain-text part first, HTML second**. RFC 2046 §5.1.4
 * mandates increasing order of preference (preferred format last) — receiving user-agents pick
 * the LAST format they can render, so HTML wins on any modern client. The plain-first ordering
 * is RFC 2046's recommended *friendly fallback for non-MIME-conformant viewers* (text-only mail
 * clients that ignore Content-Type and just splice the first body part). It is NOT about
 * "legacy MIME-aware clients" — those obey RFC 2046 and still pick HTML last. UTF-8 throughout.
 *
 * Postbox enforces a 10 MB cap on the raw message
 * ([yandex.cloud/ru/docs/postbox/concepts/limits](https://yandex.cloud/ru/docs/postbox/concepts/limits)).
 * AWS SES v2 native quota is 40 MB but our backend is Postbox — guard at the lower limit and
 * fail fast at build time rather than letting SES return a `BadRequestException` after the
 * SDK call. Audit-2026-05-09 finding (Phase 7).
 */
@Component
class PostboxRawMessageBuilder {
    private val log = LoggerFactory.getLogger(PostboxRawMessageBuilder::class.java)

    companion object {
        // Postbox limit per `concepts/limits`. Counts bytes after MIME-encoding (i.e. AFTER
        // base64 / quoted-printable expansion of HTML + plain bodies + headers + boundaries).
        private const val POSTBOX_RAW_MESSAGE_MAX_BYTES = 10 * 1024 * 1024

        // PR-22 review-fix HIGH-1 — Gmail's "[Message clipped]" threshold.
        // Messages whose RFC 5322 body exceeds this size get clipped in the
        // recipient's view; the legal footer (List-Unsubscribe, юрлицо
        // details, privacy/terms) lives at the bottom of every template, so
        // clipping HIDES the unsubscribe link — RFC 8058 + Gmail bulk-sender
        // violation under the Feb 2024 / Nov 2025 permanent requirements.
        //
        // Authoritative enforcement point: this builder runs AFTER MIME
        // wrapping + base64 + headers — the bytes here are what the
        // recipient client actually sees. The build-script check
        // (scripts/build-email-templates.js, GMAIL_BUILD_WARN_BYTES = 80 KB)
        // is an early-warning signal at the HTML-body level only and
        // does NOT account for attachments (PR-19 .ics) or wire overhead.
        private const val GMAIL_CLIP_BYTES = 102 * 1024
    }

    fun build(email: OutgoingEmail): ByteArray {
        val session = Session.getInstance(Properties())
        val message = MimeMessage(session)
        message.setFrom(InternetAddress(email.from))
        message.setRecipients(jakarta.mail.Message.RecipientType.TO, email.to)
        message.replyTo = arrayOf(InternetAddress(email.replyTo))
        message.setSubject(email.subject, "UTF-8")

        // Headers FIRST so the explicit Message-ID overrides JavaMail's auto-generated one.
        // setHeader replaces; addHeader appends. We use setHeader because each compliance key
        // must appear exactly once.
        email.headers.forEach { (name, value) -> message.setHeader(name, value) }

        // Body assembly. Two shapes:
        //  - No attachments: multipart/alternative {plain, html} — original PR-9 path.
        //  - With attachments (PR-19, e.g. .ics calendar invite): wrap the
        //    alternative body inside multipart/mixed and add each
        //    EmailAttachment as a sibling part. Order matters: alternative
        //    body MUST be the first child of mixed so non-MIME-conformant
        //    clients (text-only mail readers) splice the alternative as
        //    the message body and treat attachments as separate files.
        val alternativeBody = MimeMultipart("alternative")
        val plainPart = MimeBodyPart()
        plainPart.setText(email.plainBody, "UTF-8")
        plainPart.setHeader("Content-Transfer-Encoding", "quoted-printable")
        alternativeBody.addBodyPart(plainPart)

        val htmlPart = MimeBodyPart()
        htmlPart.setContent(email.htmlBody, "text/html; charset=UTF-8")
        htmlPart.setHeader("Content-Transfer-Encoding", "quoted-printable")
        alternativeBody.addBodyPart(htmlPart)

        if (email.attachments.isEmpty()) {
            message.setContent(alternativeBody)
        } else {
            val mixedBody = MimeMultipart("mixed")
            // First part: the alternative body, wrapped in a MimeBodyPart
            // because MimeMultipart can only contain MimeBodyPart children.
            val alternativeWrapper = MimeBodyPart()
            alternativeWrapper.setContent(alternativeBody)
            mixedBody.addBodyPart(alternativeWrapper)
            // Subsequent parts: one BodyPart per attachment.
            for (attachment in email.attachments) {
                val part = MimeBodyPart()
                val dataSource = ByteArrayDataSource(attachment.bytes, attachment.contentType)
                dataSource.name = attachment.filename
                part.dataHandler = DataHandler(dataSource)
                part.fileName = attachment.filename
                // Content-Disposition selects how the recipient client renders
                // this part. inline = render in body (cid: refs); attachment =
                // download. .ics is always attachment — the recipient's
                // calendar app picks it up via the file association.
                part.disposition = if (attachment.inline) "inline" else "attachment"
                // base64 because attachments are binary; quoted-printable
                // would corrupt non-ASCII bytes in calendar SUMMARY/DESCRIPTION
                // fields after a UTF-8 round-trip.
                part.setHeader("Content-Transfer-Encoding", "base64")
                mixedBody.addBodyPart(part)
            }
            message.setContent(mixedBody)
        }
        // saveChanges() generates MIME-Version + finalises content-type boundaries. It ALSO
        // regenerates Message-ID to a JavaMail-flavoured `<timestamp.counter@hostname>`
        // — our deterministic `<{deliveryId}@qleex.com>` set above gets clobbered. Re-apply
        // every compliance header AFTER saveChanges so the wire bytes carry exactly what
        // EmailTemplateRenderer produced. Verified by `YandexPostboxEmailProviderTest`
        // (decodes the SES RawMessage payload and asserts every header).
        message.saveChanges()
        email.headers.forEach { (name, value) -> message.setHeader(name, value) }

        return ByteArrayOutputStream().use { out ->
            message.writeTo(out)
            val bytes = out.toByteArray()
            check(bytes.size <= POSTBOX_RAW_MESSAGE_MAX_BYTES) {
                "Outgoing email exceeds Postbox 10 MB raw-message limit: ${bytes.size} bytes " +
                    "(template=${email.tags["template"]}, deliveryId=${email.deliveryId}). " +
                    "Trim the body or move the attachment to S3 + signed link."
            }
            // PR-22 review-fix HIGH-1 — authoritative Gmail clip check. Runs
            // on the actual wire bytes (multipart wrapping + headers +
            // base64 attachments included), so the 102 KB threshold matches
            // Gmail's measurement. Build-script check at 80 KB HTML body is
            // the early-warning trip-wire; this is the enforcement point.
            //
            // WARN-not-fail because clipping is a deliverability degradation,
            // not a hard send failure — the email still reaches the
            // recipient, just with the legal footer behind a "[Message
            // clipped]" link. Failing the send here would be more disruptive
            // than the actual user-visible damage. Operators alert on the
            // counter to investigate before the next regression repeats.
            if (bytes.size > GMAIL_CLIP_BYTES) {
                log.warn(
                    "Outgoing email exceeds Gmail 102 KB clip threshold: {} bytes " +
                        "(template={}, deliveryId={}). Recipient's Gmail view will hide the legal " +
                        "footer + List-Unsubscribe link behind a [Message clipped] link — " +
                        "RFC 8058 + Gmail bulk-sender concern. Trim the rendered HTML or move " +
                        "attachments to a CDN-hosted URL.",
                    bytes.size,
                    email.tags["template"],
                    email.deliveryId,
                )
            }
            bytes
        }
    }
}
