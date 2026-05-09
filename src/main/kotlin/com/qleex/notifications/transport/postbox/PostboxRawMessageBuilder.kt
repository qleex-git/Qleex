package com.qleex.notifications.transport.postbox

import com.qleex.notifications.transport.OutgoingEmail
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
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

    companion object {
        // Postbox limit per `concepts/limits`. Counts bytes after MIME-encoding (i.e. AFTER
        // base64 / quoted-printable expansion of HTML + plain bodies + headers + boundaries).
        private const val POSTBOX_RAW_MESSAGE_MAX_BYTES = 10 * 1024 * 1024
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

        // Body — multipart/alternative {plain, html}.
        val multipart = MimeMultipart("alternative")

        val plainPart = MimeBodyPart()
        plainPart.setText(email.plainBody, "UTF-8")
        plainPart.setHeader("Content-Transfer-Encoding", "quoted-printable")
        multipart.addBodyPart(plainPart)

        val htmlPart = MimeBodyPart()
        htmlPart.setContent(email.htmlBody, "text/html; charset=UTF-8")
        htmlPart.setHeader("Content-Transfer-Encoding", "quoted-printable")
        multipart.addBodyPart(htmlPart)

        message.setContent(multipart)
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
            bytes
        }
    }
}
