/**
 * ButtonV2 — Qleex pill CTA matching the qleex-web home page "Найти мастера"
 * primary action.
 *
 * Visual:
 *   - Solid bg (violet by default, black for master-side via mode='black')
 *   - True pill geometry (border-radius = height / 2)
 *   - Confident shadow on modern clients (Outlook drops shadow gracefully)
 *   - Strong vertical breathing room (52px tall vs v1's 48px)
 *
 * Compat:
 *   - Outlook 2016+ Win — VML `<v:roundrect arcsize="50%">` gives the pill shape
 *     even in Word renderer. Same trick as the existing shared Button.
 *   - Modern clients — `<a>` with inline styles (background, padding, radius, shadow).
 *
 * Why not extend shared Button: the shared component is locked behind a
 * git-pinned SHA — changing its visual contract would require coordinated
 * bump in two repos. Once pilot lands, this file is the source we lift
 * into the shared package.
 */
import { fonts } from '@qleex/email-components/tokens';
import { colorsV2, spacingV2 } from './tokensV2.js';

interface ButtonV2Props {
  href: string;
  label: string;
  /** 'violet' = primary client-side; 'black' = master/premium; 'brick' = destructive/recovery security alerts. */
  mode?: 'violet' | 'black' | 'brick';
  width?: number;
  height?: number;
  fontSize?: number;
}

function escapeAttr(s: string): string {
  return s.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

export function ButtonV2({
  href,
  label,
  mode = 'violet',
  width = 260,
  height = spacingV2.buttonHeight,
  fontSize = 16,
}: ButtonV2Props) {
  if (!href || href.trim() === '') {
    throw new Error('ButtonV2: href must be non-empty (use TH.attr("varName")).');
  }
  if (!label || label.trim() === '') {
    throw new Error('ButtonV2: label must be non-empty.');
  }

  // mode → colors
  const bg = mode === 'black' ? colorsV2.ctaBlack : mode === 'brick' ? colorsV2.dangerBrick : colorsV2.violet;
  const fg = '#FFFFFF';
  // Shadow color matches bg with reduced alpha. Outlook ignores box-shadow entirely.
  const shadowRgba =
    mode === 'black'
      ? 'rgba(0, 0, 0, 0.30)'
      : mode === 'brick'
        ? 'rgba(178, 58, 72, 0.35)'
        : 'rgba(124, 58, 237, 0.35)';

  const radiusPx = Math.round(height / 2); // true pill
  const safeHref = escapeAttr(href);

  const html =
    `<!--[if mso]>\n` +
    `<v:roundrect xmlns:v="urn:schemas-microsoft-com:vml" xmlns:w="urn:schemas-microsoft-com:office:word" ` +
    `href="${safeHref}" style="height:${height}px;width:${width}px;v-text-anchor:middle;" ` +
    `arcsize="50%" stroke="f" fillcolor="${bg}">\n` +
    `  <w:anchorlock/>\n` +
    `  <center style="color:${fg};font-family:${fonts.msoFallback};font-size:${fontSize}px;font-weight:bold;">${label}</center>\n` +
    `</v:roundrect>\n` +
    `<![endif]-->\n` +
    `<!--[if !mso]><!-- -->\n` +
    `<a href="${safeHref}" target="_blank" rel="noopener noreferrer" ` +
    `style="background-color:${bg};color:${fg};display:inline-block;` +
    `font-family:${fonts.body};font-size:${fontSize}px;font-weight:600;letter-spacing:0.01em;` +
    `line-height:${height}px;padding:0 ${spacingV2.buttonPadX}px;text-align:center;text-decoration:none;` +
    `border-radius:${radiusPx}px;box-shadow:0 8px 24px ${shadowRgba};">${label}</a>\n` +
    `<!--<![endif]-->`;

  return <span dangerouslySetInnerHTML={{ __html: html }} />;
}
