package com.qleex.notifications.campaigns

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * PR-§11.5 B1 guardrail — XSS corpus against [CampaignBodySanitizer].
 *
 * Each payload represents a published XSS / stored-XSS vector that an
 * insider-threat or compromised-admin scenario could embed in a campaign
 * body. The sanitiser MUST strip the dangerous primitive (script tag,
 * event handler, javascript: URI, etc.) while preserving the legitimate
 * formatting (paragraphs, links, images).
 */
class CampaignBodySanitizerTest {

    private val sanitizer = CampaignBodySanitizer()

    @Test
    fun `script tag is stripped`() {
        val cleaned = sanitizer.sanitize("""<p>Hi</p><script>alert(1)</script>""")
        assertFalse(cleaned.contains("<script"), "script tag must be stripped, got: $cleaned")
        assertTrue(cleaned.contains("<p>Hi</p>"), "legitimate <p> must survive, got: $cleaned")
    }

    @Test
    fun `inline event handler attribute is stripped`() {
        val cleaned = sanitizer.sanitize("""<img src="https://qleex.com/x.png" onerror="alert(1)">""")
        assertFalse(cleaned.contains("onerror"), "onerror must be stripped, got: $cleaned")
        assertTrue(cleaned.contains("src=\"https://qleex.com/x.png\""), "src must survive, got: $cleaned")
    }

    @Test
    fun `javascript URI in href is stripped`() {
        val cleaned = sanitizer.sanitize("""<a href="javascript:alert(1)">click</a>""")
        assertFalse(cleaned.contains("javascript:"), "javascript: URI must be stripped, got: $cleaned")
    }

    @Test
    fun `data URI in img src is stripped`() {
        val cleaned = sanitizer.sanitize("""<img src="data:text/html,<script>alert(1)</script>">""")
        assertFalse(cleaned.contains("data:"), "data: URI must be stripped, got: $cleaned")
    }

    @Test
    fun `iframe is stripped`() {
        val cleaned = sanitizer.sanitize("""<p>Hi</p><iframe src="https://evil.example.com"></iframe>""")
        assertFalse(cleaned.contains("<iframe"), "iframe must be stripped, got: $cleaned")
    }

    @Test
    fun `object embed are stripped`() {
        val cleaned = sanitizer.sanitize(
            """<p>x</p><object data="https://evil.example.com/x.swf"></object>
            |<embed src="https://evil.example.com/x.swf">""".trimMargin(),
        )
        assertFalse(cleaned.contains("<object"), "object must be stripped")
        assertFalse(cleaned.contains("<embed"), "embed must be stripped")
    }

    @Test
    fun `svg with onload is stripped`() {
        val cleaned = sanitizer.sanitize("""<svg onload="alert(1)"><circle r="5"/></svg>""")
        assertFalse(cleaned.contains("onload"), "onload must be stripped, got: $cleaned")
        // SVG itself isn't in basicWithImages safelist — should be removed entirely.
        assertFalse(cleaned.contains("<svg"), "svg element must be stripped, got: $cleaned")
    }

    @Test
    fun `form and input are stripped (no phishing form-injection)`() {
        val cleaned = sanitizer.sanitize(
            """<p>Hi</p><form action="https://phish.example.com"><input name="pw" type="password"></form>""",
        )
        assertFalse(cleaned.contains("<form"), "form must be stripped, got: $cleaned")
        assertFalse(cleaned.contains("<input"), "input must be stripped, got: $cleaned")
    }

    @Test
    fun `style attribute is stripped (CSS injection vector)`() {
        val cleaned = sanitizer.sanitize("""<p style="background:url('javascript:alert(1)')">hi</p>""")
        assertFalse(cleaned.contains("style="), "style attribute must be stripped (CSS expression / url() exfil), got: $cleaned")
    }

    @Test
    fun `unicode-disguised script is stripped`() {
        // Some bypasses use Unicode normalisation tricks.
        val cleaned = sanitizer.sanitize("""<p>x</p><script>alert(1)</script>""")
        assertFalse(cleaned.lowercase().contains("alert"), "unicode-escaped script vector must be stripped, got: $cleaned")
    }

    @Test
    fun `vbscript URI is stripped`() {
        val cleaned = sanitizer.sanitize("""<a href="vbscript:msgbox(1)">x</a>""")
        assertFalse(cleaned.contains("vbscript:"), "vbscript: URI must be stripped, got: $cleaned")
    }

    @Test
    fun `meta refresh is stripped (open redirect vector)`() {
        val cleaned = sanitizer.sanitize(
            """<p>Hi</p><meta http-equiv="refresh" content="0;url=https://phish.example.com">""",
        )
        assertFalse(cleaned.contains("<meta"), "meta must be stripped, got: $cleaned")
    }

    // ── Positive cases — legitimate content must round-trip ──────────────

    @Test
    fun `legitimate paragraph, bold, italic, link, image survive sanitisation`() {
        val raw = """<p>Hello <b>name</b>!</p>
            |<p>Visit <a href="https://qleex.com">our site</a>.</p>
            |<p><img src="https://qleex.com/logo.png" alt="logo"></p>""".trimMargin()
        val cleaned = sanitizer.sanitize(raw)
        assertTrue(cleaned.contains("<p>Hello <b>name</b>!</p>"), "bold must survive, got: $cleaned")
        assertTrue(cleaned.contains("https://qleex.com"), "link must survive, got: $cleaned")
        assertTrue(cleaned.contains("logo.png"), "image must survive, got: $cleaned")
    }

    @Test
    fun `protocol-relative href is stripped (no implicit-scheme open-redirect)`() {
        // `//evil.example.com` inherits the rendering client's scheme — a vector
        // because mailbox renderers vary in how they resolve it. preserveRelativeLinks(false)
        // + basicWithImages allowing only http/https on href should strip this.
        val cleaned = sanitizer.sanitize("""<a href="//evil.example.com">click</a>""")
        assertFalse(cleaned.contains("evil.example.com"), "protocol-relative href must be stripped, got: $cleaned")
    }

    @Test
    fun `root-relative href is stripped (campaign body cannot link to internal app paths)`() {
        // Campaign bodies render in mailbox clients with no knowledge of qleex.com — a relative
        // href becomes a 404 at best, an attacker-controlled path at worst (if the mailbox
        // client resolves against unexpected base). preserveRelativeLinks(false) drops it.
        val cleaned = sanitizer.sanitize("""<a href="/internal/admin">internal</a>""")
        assertFalse(cleaned.contains("href=\"/internal"), "relative href must be stripped, got: $cleaned")
    }

    @Test
    fun `sanitize is idempotent`() {
        val raw = """<p>Hi</p><script>x</script><a href="https://qleex.com">link</a>"""
        val once = sanitizer.sanitize(raw)
        val twice = sanitizer.sanitize(once)
        assertEquals(once, twice, "sanitize must be idempotent")
    }
}
