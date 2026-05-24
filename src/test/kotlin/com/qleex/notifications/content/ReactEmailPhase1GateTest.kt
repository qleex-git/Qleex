package com.qleex.notifications.content

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicNode
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.springframework.context.support.ResourceBundleMessageSource
import org.thymeleaf.spring6.SpringTemplateEngine
import org.thymeleaf.templatemode.TemplateMode
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver
import java.util.Locale
import java.util.UUID

/**
 * ADR 0012 Phase 1.5 — automated portion of the GATE.
 *
 * The 84-data-point matrix (3 pilot templates × 7 mail clients × 2 locales ×
 * 2 image toggles) is fundamentally a manual cross-client check; only a real
 * Yandex Mail / Outlook 2019 / Gmail / iOS Mail / Mail.ru / Apple Mail can
 * tell us how the pixels actually land.
 *
 * This test covers the **structural** half: every checkable property that
 * doesn't require a real mail-client UA. Each (template × locale) cell runs
 * ~25 assertions covering accessibility, HEAD meta, dark-mode CSS, sentinel
 * cleanliness, security (no <script> / event handlers / external fonts),
 * brand consistency, RFC 8058 unsubscribe wire, and Outlook MSO markers.
 *
 * Pass-fail of this test does NOT replace the manual matrix — but a green
 * run eliminates ~150 of the 168 yes/no checks across the 6 (template × locale)
 * cells, leaving the human reviewer to focus on rendering fidelity in the 7
 * real mail clients (Phase 1.5 manual matrix in
 * docs/runbooks/email-rx-phase1-gate.md).
 *
 * Lives on disk through Phase 4 retirement (the structural invariants stay
 * load-bearing post-migration).
 */
class ReactEmailPhase1GateTest {

    // Init order: rxOutputDir before renderer (buildReactEmailRenderer reads it).
    private val rxOutputDir = java.io.File("src/main/resources/templates/email-rx")
    private val renderer = buildReactEmailRenderer()

    // Dynamic discovery — picks up every wave's templates without per-wave
    // edit. Phase 3 waves drop .tsx files; the build emits .html under
    // templates/email-rx/; this test activates structural assertions
    // automatically.
    private val pilots: List<String>
        get() = rxOutputDir.listFiles { f -> f.name.endsWith(".html") }
            ?.map { it.name.removeSuffix(".html") }
            ?.sorted()
            ?: emptyList()

    @TestFactory
    fun `Phase 1 GATE structural invariants — pilot rx templates`(): List<DynamicNode> {
        val tests = mutableListOf<DynamicNode>()
        for (template in pilots) {
            for (langTag in listOf("ru", "en")) {
                tests += DynamicTest.dynamicTest("$template / $langTag") {
                    val locale = Locale.forLanguageTag(langTag)
                    val model = EmailPreviewFixtures.seedModel(template, locale, role = "CLIENT")
                    val rendered = renderer.render(
                        EmailTemplateRenderer.RenderInput(
                            template = template,
                            locale = locale,
                            deliveryId = UUID.fromString("11111111-2222-3333-4444-555555555555"),
                            unsubscribeUrl = "https://qleex.com/api/v1/public/notifications/unsubscribe?token=test",
                            model = model,
                        ),
                    )
                    val html = rendered.htmlBody
                    val ctx = "$template / $langTag"

                    // ── HEAD meta ──────────────────────────────────────────────
                    assertTrue(html.contains("<!DOCTYPE html") || html.contains("<!doctype html"), "$ctx: missing DOCTYPE")
                    assertTrue(
                        html.contains("lang=\"$langTag\"") || html.contains("lang='$langTag'"),
                        "$ctx: <html> missing lang=\"$langTag\"",
                    )
                    assertTrue(html.contains("charset") || html.contains("charSet"), "$ctx: missing charset meta")
                    assertTrue(html.contains("name=\"viewport\""), "$ctx: missing viewport meta")
                    assertTrue(html.contains("name=\"color-scheme\""), "$ctx: missing color-scheme meta (dark-mode signal)")
                    assertTrue(
                        html.contains("name=\"x-apple-disable-message-reformatting\""),
                        "$ctx: missing x-apple-disable-message-reformatting (iOS Mail breaks layout without it)",
                    )

                    // ── Dark-mode CSS ──────────────────────────────────────────
                    assertTrue(
                        html.contains("prefers-color-scheme: dark") || html.contains("prefers-color-scheme:dark"),
                        "$ctx: missing @media (prefers-color-scheme: dark) block",
                    )
                    listOf("qleex-bg", "qleex-card", "qleex-text", "qleex-mute", "qleex-footer-bg")
                        .forEach { cls ->
                            assertTrue(
                                html.contains(".$cls"),
                                "$ctx: dark-mode CSS doesn't reference .$cls — class hook missing",
                            )
                        }

                    // ── Outlook MSO ────────────────────────────────────────────
                    assertTrue(
                        html.contains("mso-line-height-rule"),
                        "$ctx: missing mso-line-height-rule (Outlook collapses line-height without it)",
                    )
                    // CTA-bearing templates must carry an Outlook button workaround.
                    // Phase 2.1 swapped the rectangular `mso-padding-alt` trick for
                    // a proper `<v:roundrect>` VML conditional. The OR is INTENTIONAL
                    // and permanent: this test is the broad-structural gate
                    // (engine-independent), and OutlookButtonHasVmlFallbackTest
                    // holds the stricter "must be VML, must have arcsize, must
                    // have w:anchorlock" invariant separately. Do NOT tighten
                    // this to AND — that would couple the structural gate to a
                    // specific Outlook strategy choice which Phase 4 may revisit.
                    if (template == "booking-confirmed" || template == "reminder-1h") {
                        assertTrue(
                            html.contains("mso-padding-alt") || html.contains("<v:roundrect"),
                            "$ctx: CTA template missing Outlook button workaround (neither mso-padding-alt nor <v:roundrect>)",
                        )
                    }

                    // ── Inbox preview pane ─────────────────────────────────────
                    // Hidden preheader div: react-email's <Preview> emits display:none + the text.
                    assertTrue(
                        html.contains("display:none") || html.contains("display: none"),
                        "$ctx: no hidden div — inbox preview snippet won't be set",
                    )
                    // Subject (resolved at runtime — we check the Thymeleaf hook is intact)
                    // — actual subject text comes from MessageSource and is asserted separately.
                    assertNotNull(rendered.subject, "$ctx: subject null")
                    assertFalse(rendered.subject.isBlank(), "$ctx: subject blank")
                    assertNotNull(rendered.previewText, "$ctx: preview null")
                    assertFalse(rendered.previewText.isBlank(), "$ctx: preview blank")

                    // ── 8 compliance headers (re-asserted from the renderer test) ──
                    val missingHeaders = EmailTemplateRenderer.REQUIRED_HEADERS - rendered.headers.keys
                    assertTrue(missingHeaders.isEmpty(), "$ctx: missing compliance headers: $missingHeaders")
                    assertEquals(template, rendered.headers["X-Qleex-Template"], "$ctx: X-Qleex-Template mismatch")
                    assertEquals(langTag, rendered.headers["X-Qleex-Locale"], "$ctx: X-Qleex-Locale mismatch")

                    // ── RFC 8058 List-Unsubscribe wire ─────────────────────────
                    val listUnsubscribe = rendered.headers["List-Unsubscribe"] ?: ""
                    assertTrue(listUnsubscribe.contains("https://"), "$ctx: List-Unsubscribe missing https URL")
                    assertTrue(listUnsubscribe.contains("mailto:"), "$ctx: List-Unsubscribe missing mailto fallback")
                    assertEquals(
                        "List-Unsubscribe=One-Click",
                        rendered.headers["List-Unsubscribe-Post"],
                        "$ctx: List-Unsubscribe-Post not one-click",
                    )

                    // ── Brand identity ─────────────────────────────────────────
                    // v2k canonical motif (locked 2026-05-21, commit 1703d6f) replaced
                    // the brand-logo <img> header with a CSS-text wordmark:
                    // <GradientText>Qleex</GradientText> with violet→gold gradient via
                    // background-clip:text. See LayoutV2.tsx + GradientText.tsx.
                    // The structural invariant is now wordmark presence, not <img>.
                    assertTrue(
                        html.contains(">Qleex<"),
                        "$ctx: brand wordmark text 'Qleex' missing — Layout wordmark element absent",
                    )
                    // Detect Layout variant via the body class hook the wrapper
                    // ships. Only the *client* layout (LayoutV2) carries the v2k
                    // wordmark gradient — Admin (LayoutAdminV2), Support
                    // (LayoutSupportV2), and Master (LayoutMasterV2) use
                    // utility-first / dark-theme variants with solid-color
                    // wordmarks. Suffix-based detection isn't enough because
                    // `booking-cancelled-master` etc. use LayoutMasterV2 while
                    // some -admin templates use a different shell. Reading the
                    // body class is the authoritative signal.
                    val isMasterVariant = html.contains("class=\"qleex-master")
                    val isAdminVariant = html.contains("class=\"qleex-admin")
                    val isSupportVariant = html.contains("class=\"qleex-support")
                    val isStaffOrMaster = isAdminVariant || isSupportVariant || isMasterVariant
                    if (!isStaffOrMaster) {
                        assertTrue(
                            html.contains("background-clip:text"),
                            "$ctx: wordmark gradient (background-clip:text) missing — v2k brand motif broken",
                        )
                    }

                    // Img validation (kept for any template that still embeds images
                    // — e.g. for portfolio thumbnails, attachments, decoration. v2k
                    // doesn't ship any in pilots, but the contract MUST hold for
                    // future templates: every <img> qleex.com-hosted (or cid:) + alt).
                    val imgMatches = Regex("""<img\b[^>]*>""").findAll(html).toList()
                    imgMatches.forEach { imgTag ->
                        val s = imgTag.value
                        assertTrue(
                            s.contains("alt=\"") && !s.contains("alt=\"\""),
                            "$ctx: <img> missing or empty alt: $s",
                        )
                        // Image src must come from qleex.com per ADR 0012 image strategy
                        // (until CID wiring lands in Phase 2; reject any other domain).
                        val srcMatch = Regex("""src="([^"]*)"""").find(s)
                        if (srcMatch != null) {
                            val src = srcMatch.groupValues[1]
                            assertTrue(
                                src.startsWith("https://qleex.com/") || src.startsWith("cid:"),
                                "$ctx: image src must be qleex.com or cid:, got: $src",
                            )
                        }
                    }

                    // ── Footer compliance ──────────────────────────────────────
                    // 38-ФЗ identity + 152-ФЗ purpose + RFC 8058 manage link.
                    // The Spring-side Thymeleaf engine already substituted
                    // ${legalEntityName} etc. by the time this assertion runs — so
                    // we check for the footer container's brand class (presence of
                    // a footer block) AND the manage URL Thymeleaf attribute (which
                    // is left as `th:href="${manageUrl}"` for the runtime model).
                    assertTrue(
                        html.contains("qleex-footer-bg"),
                        "$ctx: footer container (qleex-footer-bg) missing — 38-ФЗ identity block absent",
                    )
                    // Manage link: post-bridge HTML carries `th:href="${manageUrl}"`
                    // at the .html file level; Thymeleaf substitutes the model
                    // value during render. The fixture model contains
                    // `manageUrl=https://qleex.com/notifications/preferences`, so
                    // the rendered output has the resolved URL.
                    val expectedManageUrl = model["manageUrl"] as? String
                    if (expectedManageUrl != null) {
                        assertTrue(
                            html.contains("href=\"$expectedManageUrl\""),
                            "$ctx: manage URL '$expectedManageUrl' missing from rendered footer",
                        )
                    }

                    // ── Security: no script / event handlers / external fonts ──
                    assertFalse(
                        html.contains("<script"),
                        "$ctx: <script> tag found — every mail client strips them but its presence is a smell",
                    )
                    assertFalse(
                        Regex("""\bon(click|error|load|mouseover|submit)\s*=""").containsMatchIn(html),
                        "$ctx: event handler attribute found — mail clients strip + may flag as suspicious",
                    )
                    assertFalse(
                        html.contains("fonts.googleapis.com") || html.contains("fonts.gstatic.com"),
                        "$ctx: Google Fonts URL found — external font CDN doesn't work in most mail clients",
                    )

                    // ── Sentinel cleanliness ───────────────────────────────────
                    // `<th-block` (hyphen) is the BRIDGE's emitted form pre-post-process;
                    // `<th:block` (colon) is the POST-PROCESSED Thymeleaf-native form
                    // that is intentional in compiled output (Spring's Thymeleaf
                    // engine reads + consumes it at runtime). So we assert only
                    // the hyphen form is GONE (post-process did its job); the colon
                    // form survives by design.
                    listOf("__TH_", "<!--TH:", "data-th-if", "data-th-unless", "data-th-each", "<th-block")
                        .forEach { sentinel ->
                            assertFalse(
                                html.contains(sentinel),
                                "$ctx: sentinel residue '$sentinel' — bridge post-process leak",
                            )
                        }
                    // No legacy underscored sentinel either.
                    assertFalse(
                        html.contains("THYMELEAF:"),
                        "$ctx: residual THYMELEAF: placeholder — href post-process didn't fire",
                    )

                    // ── Accessibility ──────────────────────────────────────────
                    // role="presentation" on layout tables (react-email emits this by default).
                    assertTrue(
                        html.contains("role=\"presentation\""),
                        "$ctx: no role=\"presentation\" on layout tables (a11y regression)",
                    )

                    // ── Body size guard (belt-and-suspenders over the build cap) ──
                    val bytes = html.toByteArray(Charsets.UTF_8).size
                    assertTrue(
                        bytes <= 80 * 1024,
                        "$ctx: html body $bytes bytes > 80 KB Gmail-clip safety margin",
                    )

                    // ── React Fragment hydration markers ───────────────────────
                    // Phase 1.5 review caught these — must stay zero post-fix.
                    // Strip Phase 2.1 Button.tsx's intentional downlevel-revealed
                    // conditional pattern (`<!--[if !mso]><!-- -->`) before
                    // counting, since the `<!-- -->` there is part of the
                    // conditional-comment syntax for non-Outlook clients —
                    // NOT a React-emitted hydration marker.
                    val stripped = html.replace(Regex("<!--\\[if !mso\\]><!-- -->"), "")
                    val fragmentComments = Regex("<!-- -->").findAll(stripped).count()
                    assertEquals(
                        0, fragmentComments,
                        "$ctx: $fragmentComments React Fragment hydration markers in output. " +
                            "Adjacent string+element children of a React wrapper produce these — " +
                            "compose into a single string-literal child (see Var prefix= prop).",
                    )
                }
            }
        }
        return tests
    }

    /**
     * Builds a renderer forcing REACT_EMAIL for the pilots. Mirrors what
     * Phase 1.5 GATE staging would deploy via
     * `app.email.engine-by-template.<name>=react_email`.
     */
    private fun buildReactEmailRenderer(): EmailTemplateRenderer {
        val htmlResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"
            suffix = ".html"
            templateMode = TemplateMode.HTML
            characterEncoding = "UTF-8"
            isCacheable = false
            order = 1
            resolvablePatterns = setOf("email/*", "email-rx/*")
        }
        val textResolver = ClassLoaderTemplateResolver().apply {
            prefix = "templates/"
            suffix = ""
            templateMode = TemplateMode.TEXT
            characterEncoding = "UTF-8"
            isCacheable = false
            order = 2
            resolvablePatterns = setOf("email/*.txt")
        }
        val messageSource = ResourceBundleMessageSource().apply {
            setBasenames("messages/email/email", "messages/email/legal")
            setDefaultEncoding("UTF-8")
            setUseCodeAsDefaultMessage(false)
            setFallbackToSystemLocale(false)
        }
        val engine = SpringTemplateEngine().apply {
            addTemplateResolver(htmlResolver)
            addTemplateResolver(textResolver)
            setTemplateEngineMessageSource(messageSource)
        }
        // Dynamic discovery — every migrated template forced to REACT_EMAIL.
        val migrated = rxOutputDir.listFiles { f -> f.name.endsWith(".html") }
            ?.map { it.name.removeSuffix(".html") }
            ?: emptyList()
        val props = EmailEngineProperties().apply {
            engineByTemplate = migrated.associateWith { EmailEngine.REACT_EMAIL }
        }
        val flag = EmailEngineFlag(props)
        return EmailTemplateRenderer(engine, messageSource, flag)
    }
}
