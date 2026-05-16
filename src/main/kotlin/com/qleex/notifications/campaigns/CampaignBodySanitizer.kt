package com.qleex.notifications.campaigns

import org.jsoup.Jsoup
import org.jsoup.safety.Safelist
import org.springframework.stereotype.Component

/**
 * PR-§11.5 — sanitises admin-supplied campaign body HTML at WRITE time.
 *
 * Threat: a compromised admin account (or rogue insider) submits campaign
 * body containing `<script>`, event-handler attrs (`onerror`), or
 * `javascript:` URIs. Render path uses `th:utext` for the body slot (raw
 * HTML, not escaped — that's the feature), so a stored XSS payload would
 * land in user inboxes. Mail clients sandbox scripts heavily, but image-
 * loading exfiltration + click-jacking via overlay are still in scope.
 *
 * Defence-in-depth posture:
 *  1. Sanitise on WRITE (this class) — store cleaned form, never the raw.
 *  2. Render `th:utext` only on the already-sanitised column.
 *  3. CSP `script-src 'none'` at email-rendering boundary (mail clients
 *     largely ignore CSP, but consistency with web rendering).
 *
 * Allowlist policy (jsoup `Safelist.basicWithImages()` baseline):
 *  - Common formatting: `<p>`, `<a href=…>`, `<b>`, `<i>`, `<strong>`,
 *    `<em>`, `<br>`, `<ul>/<ol>/<li>`, `<blockquote>`, `<code>`.
 *  - Images: `<img src=…>` (HTTP/HTTPS only via jsoup default scheme guard).
 *  - Explicitly STRIPPED beyond the baseline: nothing extra removed,
 *    because basicWithImages already excludes `<script>`, `<iframe>`,
 *    `<object>`, `<embed>`, all `on*` event-handler attributes, and
 *    `javascript:` / `data:` URIs.
 *
 * Image-host allowlist (post-clean step):
 *  - When [EmailCampaignsProperties.allowedImageHosts] is non-empty, every
 *    surviving `<img src>` whose host is NOT in the list is stripped via a
 *    second jsoup pass.
 *  - Insider-threat mitigation: a compromised ADMIN embedding
 *    `<img src="https://attacker.com/track">` would otherwise leak the IP
 *    + User-Agent of every recipient who opens the email at scale (10k).
 *  - Empty list = allow any host (the default for ship-dark; production
 *    deployment must populate the list before flag-on).
 */
@Component
class CampaignBodySanitizer(
    private val properties: EmailCampaignsProperties,
) {

    private val safelist: Safelist = Safelist.basicWithImages()
        // basicWithImages already covers the http/https-only URI schemes via
        // its built-in default. Re-asserting here makes the intent visible
        // to a code reader who hasn't read the jsoup source.
        .preserveRelativeLinks(false)

    /**
     * Returns the sanitised form of [rawHtml]. Throws nothing on bad
     * input — jsoup is best-effort, malformed HTML is silently fixed up
     * to its closest valid equivalent.
     *
     * Idempotent: `sanitize(sanitize(x)) == sanitize(x)` for all `x`.
     */
    fun sanitize(rawHtml: String): String {
        val cleaned = Jsoup.clean(rawHtml, safelist)
        return enforceImageHostAllowlist(cleaned)
    }

    /**
     * Post-clean pass that strips `<img>` tags whose `src` host is not in
     * [EmailCampaignsProperties.allowedImageHosts]. Comparison is case-
     * insensitive on host name only; port + path ignored. Subdomains DO
     * NOT match — list explicitly. Empty allowlist = no-op.
     *
     * Idempotent: re-running on already-filtered HTML changes nothing.
     */
    private fun enforceImageHostAllowlist(html: String): String {
        val allowed = properties.allowedImageHosts
        if (allowed.isEmpty()) return html
        val allowedLower = allowed.mapTo(mutableSetOf()) { it.trim().lowercase() }
        // Parse as a fragment — Jsoup.clean returns body-only HTML, so
        // parsing as a document would wrap it in <html><body>. We want
        // the same shape we received.
        val doc = Jsoup.parseBodyFragment(html)
        doc.outputSettings().prettyPrint(false)
        doc.body().select("img[src]").forEach { img ->
            val src = img.attr("src")
            val host = extractHost(src)
            if (host == null || host !in allowedLower) {
                img.remove()
            }
        }
        return doc.body().html()
    }

    /**
     * Extract the lower-cased host from an absolute http/https URL.
     * Returns null for anything else — caller treats null as "strip".
     */
    private fun extractHost(url: String): String? = try {
        val u = java.net.URI(url)
        val scheme = u.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            null
        } else {
            u.host?.lowercase()
        }
    } catch (_: Exception) {
        null
    }
}
