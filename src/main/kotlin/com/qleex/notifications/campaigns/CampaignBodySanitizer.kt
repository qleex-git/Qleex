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
 * Future tuning: image-host allowlist (CSV property), restricted-element
 * lockdown for very-distrusted admin tiers. Not in v1 — keep the surface
 * simple, audit-trail every campaign send so the operator who introduced
 * a tracking pixel is traceable.
 */
@Component
class CampaignBodySanitizer {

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
    fun sanitize(rawHtml: String): String = Jsoup.clean(rawHtml, safelist)
}
