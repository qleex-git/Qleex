package com.qleex.common.json

import com.qleex.auth.dto.EmailOtpRequestDto
import com.qleex.auth.dto.EmailOtpVerifyDto
import com.qleex.auth.dto.MagicLinkRequestDto
import com.qleex.auth.dto.StaffLoginDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper

/**
 * The API edge must accept an address that a phone keyboard dirtied.
 *
 * Bug it pins (2026-07-27): a master could not register because a keyboard suggestion appended a
 * trailing space. qleex-web cleans the value now, but the mobile apps post JSON directly — without
 * this normalisation `@Email` answers them with a bare 400.
 */
class EmailNormalizationTest {

    private val mapper = JsonMapper.builder().build()

    @Test
    fun `leaves a clean address untouched`() {
        assertThat(EmailNormalization.normalize("user@example.com")).isEqualTo("user@example.com")
    }

    @Test
    fun `strips whatever a mobile keyboard or paste adds`() {
        val dirty = mapOf(
            "trailing space" to "user@example.com ",
            "leading space" to " user@example.com",
            "tab and newline" to "\tuser@example.com\n",
            "NBSP inside" to "user@exam\u00A0ple.com",
            "zero-width inside" to "us\u200Ber@example.com",
            "BOM" to "\uFEFFuser@example.com",
            "mailto prefix" to "mailto:user@example.com",
            "MAILTO prefix uppercase" to "MAILTO:user@example.com",
        )
        dirty.forEach { (label, raw) ->
            assertThat(EmailNormalization.normalize(raw)).describedAs(label).isEqualTo("user@example.com")
        }
    }

    @Test
    fun `preserves case — the local part is case-sensitive per RFC 5321`() {
        assertThat(EmailNormalization.normalize("User.Name@Example.com")).isEqualTo("User.Name@Example.com")
    }

    @Test
    fun `deserialises a dirty address on the OTP request DTO`() {
        val dto = mapper.readValue("""{"email":" master@gmail.com "}""", EmailOtpRequestDto::class.java)
        assertThat(dto.email).isEqualTo("master@gmail.com")
    }

    @Test
    fun `deserialises a dirty address on the OTP verify DTO`() {
        val dto = mapper.readValue(
            """{"email":"master@gmail.com\n","code":"123456"}""",
            EmailOtpVerifyDto::class.java,
        )
        assertThat(dto.email).isEqualTo("master@gmail.com")
    }

    @Test
    fun `deserialises a dirty address on the magic-link DTO`() {
        val dto = mapper.readValue("""{"email":"mailto:master@gmail.com"}""", MagicLinkRequestDto::class.java)
        assertThat(dto.email).isEqualTo("master@gmail.com")
    }

    @Test
    fun `deserialises a dirty address on the staff-login DTO without touching the password`() {
        val dto = mapper.readValue(
            """{"email":" admin@qleex.com ","password":" keep me as typed "}""",
            StaffLoginDto::class.java,
        )
        assertThat(dto.email).isEqualTo("admin@qleex.com")
        assertThat(dto.password).isEqualTo(" keep me as typed ")
    }
}
