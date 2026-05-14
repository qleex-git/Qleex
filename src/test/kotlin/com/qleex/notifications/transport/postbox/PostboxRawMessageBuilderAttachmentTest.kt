package com.qleex.notifications.transport.postbox

import com.qleex.notifications.transport.ConfigurationSet
import com.qleex.notifications.transport.EmailAttachment
import com.qleex.notifications.transport.OutgoingEmail
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.util.Properties
import java.util.UUID

/**
 * PR-19 review-fix HIGH-3 — pins the wire-format contract for the new
 * `multipart/mixed` body shape that fires when [OutgoingEmail.attachments]
 * is non-empty. The decode-and-assert pattern catches:
 *
 *  - `saveChanges()` corrupting the attachment's `Content-Transfer-Encoding`
 *  - `ByteArrayDataSource` truncating the multi-parameter Content-Type
 *    string `text/calendar; charset=UTF-8; method=REQUEST`
 *  - `Content-Disposition: attachment` + `filename` surviving header
 *    re-application
 *  - `multipart/alternative` correctly nested as the FIRST child of
 *    `multipart/mixed` (recipient-client convention; reversing it can
 *    cause attachments to render inline-embedded on some clients)
 *  - The 8 compliance headers preserved through the new body wrapping
 */
class PostboxRawMessageBuilderAttachmentTest {

    private val builder = PostboxRawMessageBuilder()

    private val baseHeaders = mapOf(
        "List-Unsubscribe" to "<https://qleex.com/u?token=stub>, <mailto:unsub@qleex.com>",
        "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
        "Auto-Submitted" to "auto-replied",
        "X-Auto-Response-Suppress" to "All",
        "Precedence" to "bulk",
        "Message-ID" to "<aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@qleex.com>",
        "X-Qleex-Template" to "booking-confirmed",
        "X-Qleex-Locale" to "ru",
    )

    private fun makeEmail(attachments: List<EmailAttachment> = emptyList()) = OutgoingEmail(
        deliveryId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"),
        to = "client@example.com",
        from = "Qleex <noreply@qleex.com>",
        replyTo = "support@qleex.com",
        subject = "Запись подтверждена",
        htmlBody = "<p>Здравствуйте</p>",
        plainBody = "Здравствуйте",
        headers = baseHeaders,
        tags = mapOf("template" to "booking-confirmed"),
        configurationSet = ConfigurationSet.TRANSACTIONAL_UNTRACKED,
        attachments = attachments,
    )

    private fun decode(bytes: ByteArray): MimeMessage {
        val session = Session.getInstance(Properties())
        return MimeMessage(session, ByteArrayInputStream(bytes))
    }

    @Test
    fun `no attachments — multipart-alternative body, plain first then html (PR-9 baseline preserved)`() {
        val bytes = builder.build(makeEmail(attachments = emptyList()))
        val message = decode(bytes)
        assertTrue(
            message.contentType.startsWith("multipart/alternative"),
            "Expected multipart/alternative top-level when no attachments, got ${message.contentType}",
        )
        val multipart = message.content as MimeMultipart
        assertEquals(2, multipart.count, "Expected 2 body parts: plain + html")
        assertTrue(multipart.getBodyPart(0).contentType.startsWith("text/plain"))
        assertTrue(multipart.getBodyPart(1).contentType.startsWith("text/html"))
    }

    @Test
    fun `with attachment — multipart-mixed top-level, alternative is FIRST child, attachment is SECOND`() {
        val ics = EmailAttachment(
            filename = "qleex-booking-aaaa.ics",
            contentType = "text/calendar; charset=UTF-8; method=REQUEST",
            bytes = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n".toByteArray(Charsets.UTF_8),
        )
        val bytes = builder.build(makeEmail(attachments = listOf(ics)))
        val message = decode(bytes)
        assertTrue(
            message.contentType.startsWith("multipart/mixed"),
            "Expected multipart/mixed top-level when attachment present, got ${message.contentType}",
        )
        val mixed = message.content as MimeMultipart
        assertEquals(2, mixed.count, "Expected 2 body parts: alternative + attachment")
        // First child MUST be multipart/alternative (recipient-client
        // convention; reversing breaks inline-vs-attachment rendering on
        // some clients).
        assertTrue(
            mixed.getBodyPart(0).contentType.startsWith("multipart/alternative"),
            "First body part of mixed must be multipart/alternative, got ${mixed.getBodyPart(0).contentType}",
        )
        // Second child = the .ics attachment.
        val attachmentPart = mixed.getBodyPart(1)
        // CRITICAL: full Content-Type with parameters preserved through
        // ByteArrayDataSource + saveChanges() round-trip. Without the
        // method=REQUEST parameter the recipient client falls back from
        // inline "Add to Calendar" CTA to a generic file download.
        val ct = attachmentPart.contentType
        assertTrue(ct.startsWith("text/calendar"), "Expected text/calendar, got $ct")
        assertTrue(ct.contains("method=REQUEST", ignoreCase = true), "method=REQUEST parameter lost: $ct")
        assertTrue(ct.contains("charset=UTF-8", ignoreCase = true), "charset=UTF-8 parameter lost: $ct")
        // Filename preserved on Content-Disposition.
        assertEquals("qleex-booking-aaaa.ics", attachmentPart.fileName)
    }

    @Test
    fun `attachment Content-Disposition is 'attachment' (download), not 'inline' (embed)`() {
        val ics = EmailAttachment(
            filename = "x.ics",
            contentType = "text/calendar",
            bytes = "BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n".toByteArray(Charsets.UTF_8),
        )
        val bytes = builder.build(makeEmail(attachments = listOf(ics)))
        val message = decode(bytes)
        val mixed = message.content as MimeMultipart
        val attachmentPart = mixed.getBodyPart(1)
        // disposition is "attachment" — recipient client treats as a download
        // file association (.ics → calendar app), not an embedded body part.
        assertEquals("attachment", attachmentPart.disposition)
    }

    @Test
    fun `attachment Content-Transfer-Encoding is base64 — survives saveChanges() re-application`() {
        // PR-19 base64 encoding required for binary fidelity (UTF-8 bytes
        // in calendar SUMMARY/DESCRIPTION would corrupt under
        // quoted-printable on some encoders).
        val ics = EmailAttachment(
            filename = "x.ics",
            contentType = "text/calendar",
            bytes = "BEGIN:VCALENDAR\r\nSUMMARY:Тест\r\nEND:VCALENDAR\r\n".toByteArray(Charsets.UTF_8),
        )
        val bytes = builder.build(makeEmail(attachments = listOf(ics)))
        val message = decode(bytes)
        val mixed = message.content as MimeMultipart
        val attachmentPart = mixed.getBodyPart(1)
        val cte = attachmentPart.getHeader("Content-Transfer-Encoding")?.firstOrNull()
        assertEquals("base64", cte, "Content-Transfer-Encoding lost or rewritten")
    }

    @Test
    fun `8 compliance headers preserved through multipart-mixed wrapping`() {
        // The PR-9 saveChanges()-clobbers-Message-ID lesson — same risk for
        // every compliance header when the body shape changes. Verify all 8
        // round-trip in the multipart/mixed path.
        val ics = EmailAttachment(
            filename = "x.ics",
            contentType = "text/calendar",
            bytes = "BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n".toByteArray(Charsets.UTF_8),
        )
        val bytes = builder.build(makeEmail(attachments = listOf(ics)))
        val message = decode(bytes)
        for ((name, expectedValue) in baseHeaders) {
            val actual = message.getHeader(name)?.firstOrNull()
            assertNotNull(actual, "Compliance header missing in wire output: $name")
            assertEquals(expectedValue, actual, "Compliance header value mismatch: $name")
        }
    }

    @Test
    fun `attachment bytes round-trip — base64 decode reconstitutes the original payload`() {
        val payload = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nSUMMARY:Стрижка у Анны\r\nEND:VCALENDAR\r\n"
        val ics = EmailAttachment(
            filename = "x.ics",
            contentType = "text/calendar",
            bytes = payload.toByteArray(Charsets.UTF_8),
        )
        val bytes = builder.build(makeEmail(attachments = listOf(ics)))
        val message = decode(bytes)
        val mixed = message.content as MimeMultipart
        val attachmentPart = mixed.getBodyPart(1)
        val decodedBytes = attachmentPart.inputStream.readAllBytes()
        assertEquals(
            payload,
            String(decodedBytes, Charsets.UTF_8),
            "Attachment payload corrupted in the round-trip — base64 encoding/decoding lost data",
        )
    }
}
