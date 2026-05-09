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
 * The message is `multipart/alternative` with the plain-text part FIRST (so any client that
 * picks the first part — there are still some legacy ones — gets readable text) and the HTML
 * part second. UTF-8 throughout.
 */
@Component
class PostboxRawMessageBuilder {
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
            out.toByteArray()
        }
    }
}
