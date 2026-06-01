package com.qleex.notifications.synthetic

import com.qleex.notifications.email.EmailCanaryProperties
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Behavioural contract for [EmailSyntheticStartupValidator]:
 *  - enabled=false → silent OK regardless of any other field.
 *  - enabled=true + blank recipient → throw with actionable message.
 *  - enabled=true + recipient == canary recipient → throw (bucketing collision).
 *  - enabled=true + recipient on public-mail domain → throw (user-collision risk).
 *  - enabled=true + valid recipient on engineering-owned domain → silent OK.
 */
class EmailSyntheticStartupValidatorTest {

    private val canary = EmailCanaryProperties(enabled = true, recipient = "canary@qleex.com")

    private fun build(props: EmailSyntheticProperties) =
        EmailSyntheticStartupValidator(properties = props, canaryProperties = canary)

    @Test
    fun `disabled — silent OK with any recipient`() {
        assertDoesNotThrow {
            build(EmailSyntheticProperties(enabled = false, recipient = "")).validate()
        }
        assertDoesNotThrow {
            build(EmailSyntheticProperties(enabled = false, recipient = "gmail@gmail.com")).validate()
        }
    }

    @Test
    fun `enabled with blank recipient — throws actionable IllegalStateException`() {
        val ex = assertThrows(IllegalStateException::class.java) {
            build(EmailSyntheticProperties(enabled = true, recipient = "")).validate()
        }
        assertTrue(
            ex.message!!.contains("app.email.synthetic.recipient is blank"),
            "Expected actionable error pointing at the missing property; got: ${ex.message}",
        )
        assertTrue(
            ex.message!!.contains("synthetic@qleex.com") ||
                ex.message!!.contains("docs/runbooks/email-synthetic-monitor.md"),
            "Expected runbook pointer or example mailbox; got: ${ex.message}",
        )
    }

    @Test
    fun `enabled with recipient equal to canary — throws with bucketing-collision rationale`() {
        val ex = assertThrows(IllegalStateException::class.java) {
            build(
                EmailSyntheticProperties(enabled = true, recipient = "canary@qleex.com"),
            ).validate()
        }
        assertTrue(
            ex.message!!.contains("distinct from") || ex.message!!.contains("bucketing"),
            "Expected explanation of canary vs synthetic separation; got: ${ex.message}",
        )
    }

    @Test
    fun `enabled with case-insensitive recipient match to canary — throws`() {
        val ex = assertThrows(IllegalStateException::class.java) {
            build(
                EmailSyntheticProperties(enabled = true, recipient = "CANARY@qleex.com"),
            ).validate()
        }
        assertTrue(ex.message!!.contains("distinct from"))
    }

    @Test
    fun `enabled with public-mail-domain recipient — throws with user-collision rationale`() {
        val publicDomains = listOf(
            "gmail.com", "mail.ru", "yandex.ru", "outlook.com", "icloud.com",
            // Review-fix M5 (2026-05-18) — RU-market additions.
            "rambler.ru", "mailbox.ru", "internet.ru",
        )
        publicDomains.forEach { domain ->
            val ex = assertThrows(IllegalStateException::class.java) {
                build(
                    EmailSyntheticProperties(enabled = true, recipient = "synthetic@$domain"),
                ).validate()
            }
            assertTrue(
                ex.message!!.contains("public-mail domain") ||
                    ex.message!!.contains(domain),
                "Expected public-domain rejection for $domain; got: ${ex.message}",
            )
        }
    }

    @Test
    fun `enabled with engineering-owned domain — silent OK`() {
        val validDomains = listOf("qleex.com", "internal.qleex.com", "mail.qleex.com", "noreply.qleex.com")
        validDomains.forEach { domain ->
            assertDoesNotThrow {
                build(
                    EmailSyntheticProperties(enabled = true, recipient = "synthetic@$domain"),
                ).validate()
            }
        }
    }

    @Test
    fun `enabled with whitespace-only recipient — treated as blank`() {
        val ex = assertThrows(IllegalStateException::class.java) {
            build(EmailSyntheticProperties(enabled = true, recipient = "   ")).validate()
        }
        // Same actionable message as blank — validator should trim before checking.
        assertEquals(true, ex.message!!.contains("is blank"))
    }
}
