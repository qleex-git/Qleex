/**
 * CTA Button with Outlook MSO VML fallback (ADR 0012 Phase 2.1).
 *
 * @react-email/components v0.0.32's <Button> uses an mso-padding-alt +
 * hidden-spacer trick that produces a styled RECTANGULAR anchor in
 * Outlook 2019 Windows — no rounded corners (the Word renderer ignores
 * border-radius). Phase 1.4 review flagged this as MEDIUM-5.
 *
 * This Button component emits TWO variants wrapped in MSO conditional
 * comments, mirroring MJML's <mj-button> output strategy:
 *
 *   1. <!--[if mso]> ... <v:roundrect ...> ... </v:roundrect> <![endif]-->
 *      Outlook's Word renderer parses VML and produces a rounded button.
 *   2. <!--[if !mso]><!-- --> ... <a> ... </a> <!--<![endif]-->
 *      Everyone else (Gmail, Yandex Mail, Apple Mail, iOS Mail, etc.)
 *      ignores the conditional and renders the modern anchor.
 *
 * Both variants honor the THYMELEAF: href post-process — the build-time
 * regex matches `href="THYMELEAF:varName"` regardless of element tag, so
 * the v:roundrect gets the same th:href substitution as the anchor.
 *
 * The whole thing is emitted as raw HTML via dangerouslySetInnerHTML
 * because React escapes `<`, `>`, `&` in text content — conditional
 * comments wouldn't survive normal JSX. The wrapping <span> is HTML5-
 * legal in any inline context and is invisible to layout (no styling).
 *
 * Required call-site contract:
 *  - `href` MUST come from `TH.attr('varName')` (returns 'THYMELEAF:...').
 *    The post-process converts to `href="#" th:href="${...}"`.
 *  - `label` is the literal text content. Pass a bridge expression
 *    (`'[[#{key}]]'` or `'[[${var}]]'`) for Thymeleaf substitution.
 *  - `width` (default 200) MUST be wide enough to fit the longest
 *    localised label — Outlook VML respects width strictly, modern
 *    anchor stretches. Defaults work for the canonical CTA labels
 *    (Buy / Подтвердить / Перейти к записи).
 *  - `bgColor` / `textColor` / `fontSize` / `arcsize` — brand tokens
 *    by default; templates can override per design.
 */
import type { ReactNode } from 'react';
import { colors, fonts } from '../_lib/tokens';

interface ButtonProps {
  /**
   * Result of `TH.attr('varName')` — emits `THYMELEAF:varName` which the
   * build-time post-process rewrites to `th:href="${varName}"`. Direct
   * string URLs work too but lose the Thymeleaf substitution path.
   */
  href: string;
  /**
   * Text content. May contain Thymeleaf bridge expressions like
   * `[[#{key}]]` or `[[${var}]]`. **MUST NOT contain user-controlled
   * text**: the label is interpolated raw into the dangerouslySetInnerHTML
   * payload so the bridge expressions pass through unescaped. Email
   * templates are author-written (engineering team) and this trust model
   * is enforced socially; a future template that needs to render
   * user-controlled text (e.g., gift-card personal message) must use a
   * different component with proper escaping. See LegalFooter.tsx + the
   * `personalMessage` migration note in ADR 0012.
   */
  label: string;
  width?: number; // px, default 220 — fits Russian CTAs ("Подтвердить запись" ≈ 180px)
  height?: number; // px, default 48
  bgColor?: string; // default brand violet
  textColor?: string; // default white
  fontSize?: number; // px, default 15
  /**
   * VML arcsize as a percent. The spec: `arcsize = (cornerRadius /
   * (height / 2)) × 100`. Default `50%` → 12 px radius for a 48 px-tall
   * button, matching the brand `borderRadius: '12px'` token. **DO NOT**
   * pass `25%` (an earlier draft default) — that produces 6 px corners
   * which look square-ish in Outlook 2019.
   */
  arcsize?: string;
  fontWeight?: number; // default 600
}

function escapeAttr(s: string): string {
  return s.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

export function Button({
  href,
  label,
  width = 220,
  height = 48,
  bgColor = colors.violet,
  textColor = '#FFFFFF',
  fontSize = 15,
  arcsize = '50%',
  fontWeight = 600,
}: ButtonProps): ReactNode {
  // Code-reviewer pass on Phase 2 commit `184134d` caught two missing guards:
  //  - href must be non-empty: today every call site uses TH.attr() which
  //    is non-empty, but a future typo could silently emit a broken
  //    href="" anchor that no client links. Fail fast at build time.
  //  - label must be non-empty: empty CTAs are always wrong.
  if (!href || href.trim() === '') {
    throw new Error('Button: href must be non-empty (use TH.attr("varName")).');
  }
  if (!label || label.trim() === '') {
    throw new Error('Button: label must be non-empty.');
  }
  const radiusPx = Math.round((height * parseInt(arcsize, 10)) / 100 / 2);
  const safeHref = escapeAttr(href);
  // Bridge expressions ([[#{key}]] / [[${var}]]) MUST pass through unescaped
  // so Thymeleaf can substitute at runtime. The label is therefore inlined
  // raw — call sites are trusted (template authors, not user input).
  const html =
    `<!--[if mso]>\n` +
    `<v:roundrect xmlns:v="urn:schemas-microsoft-com:vml" xmlns:w="urn:schemas-microsoft-com:office:word" ` +
    `href="${safeHref}" style="height:${height}px;width:${width}px;v-text-anchor:middle;" ` +
    `arcsize="${arcsize}" stroke="f" fillcolor="${bgColor}">\n` +
    `  <w:anchorlock/>\n` +
    `  <center style="color:${textColor};font-family:${fonts.msoFallback};font-size:${fontSize}px;font-weight:bold;">${label}</center>\n` +
    `</v:roundrect>\n` +
    `<![endif]-->\n` +
    `<!--[if !mso]><!-- -->\n` +
    `<a href="${safeHref}" target="_blank" rel="noopener noreferrer" ` +
    `style="background-color:${bgColor};color:${textColor};display:inline-block;` +
    `font-family:${fonts.body};font-size:${fontSize}px;font-weight:${fontWeight};` +
    `line-height:${height}px;padding:0 28px;text-align:center;text-decoration:none;` +
    `border-radius:${radiusPx}px;">${label}</a>\n` +
    `<!--<![endif]-->`;

  // <span> wrapper: HTML5-legal anywhere inline content is allowed; Outlook
  // ignores it inside the conditional path; modern clients see it as a
  // transparent inline wrapper around the <a>.
  return <span dangerouslySetInnerHTML={{ __html: html }} />;
}
