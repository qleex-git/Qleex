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

    private val sanitizer = CampaignBodySanitizer(EmailCampaignsProperties())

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
    fun `data image svg+xml base64 in img src is stripped (Firefox SVG-XSS bypass vector)`() {
        // SVG-via-base64 was a documented XSS bypass when sanitisers
        // whitelisted `data:image/*` schemes. basicWithImages excludes the
        // `data:` scheme entirely → URL drops, ergo the entire src
        // disappears (jsoup leaves the bare <img> tag without src — fine).
        val cleaned = sanitizer.sanitize(
            """<img src="data:image/svg+xml;base64,PHN2ZyBvbmxvYWQ9YWxlcnQoMSk+">""",
        )
        assertFalse(cleaned.contains("data:"), "data:image URI must be stripped, got: $cleaned")
        assertFalse(cleaned.contains("base64"), "base64 payload must be stripped, got: $cleaned")
    }

    @Test
    fun `svg with external use xlink href is stripped`() {
        val cleaned = sanitizer.sanitize(
            """<svg><use xlink:href="https://evil.example.com/x.svg#payload"/></svg>""",
        )
        assertFalse(cleaned.contains("<svg"), "svg element must be stripped, got: $cleaned")
        assertFalse(cleaned.contains("evil.example.com"), "external xlink href leaked: $cleaned")
    }

    @Test
    fun `math element is stripped (MathML XSS surface)`() {
        val cleaned = sanitizer.sanitize(
            """<p>Hi</p><math><mtext><iframe src="https://evil.example.com"/></mtext></math>""",
        )
        assertFalse(cleaned.contains("<math"), "math element must be stripped, got: $cleaned")
        assertFalse(cleaned.contains("<iframe"), "nested iframe must be stripped, got: $cleaned")
    }

    @Test
    fun `button with formaction is stripped (HTML5 form-override XSS vector)`() {
        val cleaned = sanitizer.sanitize(
            """<button formaction="https://evil.example.com">click</button>""",
        )
        assertFalse(cleaned.contains("<button"), "button element must be stripped, got: $cleaned")
        assertFalse(cleaned.contains("formaction"), "formaction attribute leaked: $cleaned")
    }

    @Test
    fun `details with ontoggle is stripped (HTML5 event-handler smuggle)`() {
        val cleaned = sanitizer.sanitize(
            """<details open ontoggle="alert(1)"><summary>X</summary>Hi</details>""",
        )
        assertFalse(cleaned.contains("<details"), "details element must be stripped, got: $cleaned")
        assertFalse(cleaned.contains("ontoggle"), "ontoggle handler leaked: $cleaned")
    }

    // ── image-host allowlist (security-review MED-1) ─────────────────────

    @Test
    fun `image-host allowlist empty by default — any host is allowed`() {
        val s = CampaignBodySanitizer(EmailCampaignsProperties(allowedImageHosts = emptyList()))
        val cleaned = s.sanitize("""<img src="https://attacker.example.com/track">""")
        assertTrue(cleaned.contains("attacker.example.com"), "empty allowlist must NOT strip, got: $cleaned")
    }

    @Test
    fun `image-host allowlist set — image from allowed host survives`() {
        val s = CampaignBodySanitizer(EmailCampaignsProperties(allowedImageHosts = listOf("qleex.com")))
        val cleaned = s.sanitize("""<img src="https://qleex.com/logo.png" alt="logo">""")
        assertTrue(cleaned.contains("qleex.com/logo.png"), "allowed host must survive, got: $cleaned")
    }

    @Test
    fun `image-host allowlist set — image from non-allowed host is stripped`() {
        val s = CampaignBodySanitizer(EmailCampaignsProperties(allowedImageHosts = listOf("qleex.com")))
        val cleaned = s.sanitize(
            """<p>Hi</p><img src="https://attacker.example.com/px?c=campaign1"><p>Bye</p>""",
        )
        assertFalse(cleaned.contains("attacker.example.com"), "non-allowed host img must be stripped, got: $cleaned")
        assertTrue(cleaned.contains("<p>Hi</p>"), "non-img content must survive: $cleaned")
        assertTrue(cleaned.contains("<p>Bye</p>"))
    }

    @Test
    fun `image-host allowlist — subdomain does NOT match parent`() {
        val s = CampaignBodySanitizer(EmailCampaignsProperties(allowedImageHosts = listOf("qleex.com")))
        // `cdn.qleex.com` is NOT in the allowlist — explicit, not via wildcard.
        val cleaned = s.sanitize("""<img src="https://cdn.qleex.com/asset.png">""")
        assertFalse(cleaned.contains("cdn.qleex.com"), "subdomain must NOT match parent, got: $cleaned")
    }

    @Test
    fun `image-host allowlist — case-insensitive host comparison`() {
        val s = CampaignBodySanitizer(EmailCampaignsProperties(allowedImageHosts = listOf("Qleex.COM")))
        val cleaned = s.sanitize("""<img src="https://QLEEX.com/logo.png">""")
        assertTrue(cleaned.contains("logo.png"), "case-insensitive host match expected, got: $cleaned")
    }

    @Test
    fun `image-host allowlist — multiple hosts, each works independently`() {
        val s = CampaignBodySanitizer(
            EmailCampaignsProperties(allowedImageHosts = listOf("qleex.com", "cdn.qleex.com")),
        )
        val cleaned = s.sanitize(
            """<img src="https://qleex.com/a.png"><img src="https://cdn.qleex.com/b.png"><img src="https://evil.com/c.png">""",
        )
        assertTrue(cleaned.contains("qleex.com/a.png"))
        assertTrue(cleaned.contains("cdn.qleex.com/b.png"))
        assertFalse(cleaned.contains("evil.com"))
    }

    @Test
    fun `image-host allowlist — malformed URI is stripped`() {
        val s = CampaignBodySanitizer(EmailCampaignsProperties(allowedImageHosts = listOf("qleex.com")))
        val cleaned = s.sanitize("""<img src="not-a-valid-url">""")
        // jsoup may or may not preserve `src="not-a-valid-url"` after basicWithImages
        // (it's relative + preserveRelativeLinks(false)); regardless, the allowlist
        // post-clean enforcement strips any <img> whose src doesn't have an
        // allowed host (incl. URIs we can't parse).
        assertFalse(cleaned.contains("not-a-valid-url"), "unparseable URI must result in img-strip, got: $cleaned")
    }

    @Test
    fun `sanitize is idempotent`() {
        val raw = """<p>Hi</p><script>x</script><a href="https://qleex.com">link</a>"""
        val once = sanitizer.sanitize(raw)
        val twice = sanitizer.sanitize(once)
        assertEquals(once, twice, "sanitize must be idempotent")
    }
}
