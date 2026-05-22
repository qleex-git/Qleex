/**
 * LayoutV2 — Qleex email page-level shell, v2k canonical motif.
 *
 * Locked 2026-05-21 against `build/email-previews/otp-login__v2k.html` after
 * the user signed off on the design. Full specification lives in memory:
 * `email-v2k-motif.md`. Anti-patterns are documented there too — do not
 * deviate without re-reading.
 *
 * Shell composition (every email):
 *   1. Body bg — lavender→warm-white vertical wash
 *   2. 600px outer card — radius 20, soft shadow, 1px lavender hairline
 *   3. Wordmark — Lora 600 NORMAL (NOT italic, NOT 500), violet→gold gradient
 *      via background-clip:text. Matches qleex.com <GradientText> exactly.
 *   4. 4px full-width violet→gold gradient bar — mirrors /bookings progress
 *      bar on qleex-web. (The previous 48px gold hairline was off-brand.)
 *   5. {children} — per-template content (compose from sibling primitives:
 *      SmallCapsLabel, HeroHeading, CodeFrame, AntiPhishingBlock, etc.)
 *
 * Outlook safety: hand-built <html>+<Head> (react-email's <Html> doesn't
 * expose data-th-lang). The 4px gradient bar uses bgcolor fallback (solid
 * violet) for Outlook; Apple Mail / Gmail / Yandex see the full gradient.
 *
 * Dark mode: classes hooked on EVERY element (qleex-bg / qleex-card /
 * qleex-text / qleex-text-secondary / qleex-mute / qleex-footer-bg /
 * qleex-divider / qleex-frame-gold / qleex-tile / qleex-text-bright /
 * qleex-action-link / qleex-warn-* / qleex-gold-cap). The boosted-
 * specificity overrides in the inlined <style> are non-negotiable —
 * `.qleex-card td` (0,1,1) eats `.qleex-tile` (0,1,0) without them.
 */
import type { ReactNode } from 'react';
import { Body, Container, Head, Preview, Section } from '@react-email/components';
import { HeadMeta } from '@qleex/email-components/components/HeadMeta';
import { fonts } from '@qleex/email-components/tokens';
import { colorsV2, spacingV2, typographyV2 } from './tokensV2.js';
import { GradientText } from './GradientText.js';

interface LayoutV2Props {
  lang?: 'ru' | 'en';
  /**
   * Audience-specific wordmark slot. When omitted, defaults to the client
   * "Qleex" violet→gold gradient. Master/admin/support templates should
   * import the matching component from `./WordmarkVariants.js` and pass it.
   * Role-branched templates (client OR master, decided at render time) pass
   * a Show/Hide conditional containing both variants. See reminder-24h.tsx.
   */
  wordmark?: ReactNode;
  children: ReactNode;
}

const bodyStyle = {
  margin: 0,
  padding: 0,
  fontFamily: fonts.body,
  // 2026-05-22: solid lavender frame (was lavender→cream gradient that
  // bottomed out at #FAFAF8 past 320px, making the bottom padding-band
  // read as white). Outlook MSO renderer ignores background-image so the
  // solid colour keeps top + bottom strips consistent there too.
  backgroundColor: colorsV2.bodyGradientTop,
} as const;

const outerPaddingTable = {
  width: '100%',
  padding: `${spacingV2.bodyOuterPadding} 0`,
} as const;

const containerStyle = {
  maxWidth: spacingV2.emailWidth,
  margin: '0 auto',
  backgroundColor: colorsV2.surfaceCard,
  boxShadow: '0 12px 40px rgba(124, 58, 237, 0.08), 0 2px 8px rgba(26, 22, 37, 0.04)',
  borderRadius: '20px',
  border: `1px solid ${colorsV2.hairlineFaint}`,
  overflow: 'hidden' as const,
} as const;

const wordmarkSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `56px ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const wordmarkTextStyle = {
  ...typographyV2.wordmark,
  margin: 0,
  display: 'inline-block',
} as const;

// 4px full-width violet→gold gradient bar (mirrors qleex.com /bookings
// progress bar). Section padding 0 so the bar reaches the card edges.
const gradientBarSectionStyle = {
  padding: 0,
  margin: 0,
} as const;

const gradientBarTdStyle = {
  height: '4px',
  backgroundColor: colorsV2.gradientStart, // Outlook solid-violet fallback
  backgroundImage: `linear-gradient(90deg, ${colorsV2.gradientStart} 0%, ${colorsV2.gradientEnd} 100%)`,
  lineHeight: '0',
  fontSize: '0',
} as const;

// v2k dark-mode CSS — must be inlined here because shared HeadMeta predates
// the v2k primitives and lacks the boosted-specificity overrides for
// .qleex-frame-gold / .qleex-tile / .qleex-text-bright / .qleex-action-link /
// .qleex-warn-* / .qleex-gold-cap. See email-v2k-motif.md for the rationale
// on each override's specificity (0,2,1 to beat .qleex-card td at 0,1,1).
const v2kStyleBlock = `
  .qleex-text-mso { mso-line-height-rule: exactly; }
  .qleex-tnum {
    font-variant-numeric: tabular-nums;
    -moz-font-feature-settings: "tnum";
    -webkit-font-feature-settings: "tnum";
    font-feature-settings: "tnum";
  }
  @media (prefers-color-scheme: dark) {
    .qleex-tile-digit { color: ${colorsV2.violetCodeDark} !important; }
    .qleex-warn-box, .qleex-warn-box td { background-color: ${colorsV2.warnBgDark} !important; }
    .qleex-warn-text { color: ${colorsV2.warnTitleDark} !important; }
    .qleex-warn-body { color: ${colorsV2.warnBodyDark} !important; }
    .qleex-gold-cap { color: ${colorsV2.goldCapDark} !important; }
    /* Specificity-boosted: beat .qleex-card td (0,1,1) with (0,2,1) */
    td.qleex-frame-gold,
    .qleex-card td.qleex-frame-gold { background-color: ${colorsV2.gradientEnd} !important; }
    td.qleex-tile,
    .qleex-card td.qleex-tile { background-color: ${colorsV2.violetTileDark} !important; }
    .qleex-text-bright { color: #FAFAF8 !important; }
    .qleex-action-link { color: ${colorsV2.actionLinkDark} !important; }
  }
`;

export function LayoutV2({ lang = 'ru', wordmark, children }: LayoutV2Props) {
  // Default = client "Qleex" gradient. Audience variants (Pro / Admin /
  // Support) come from `_local/WordmarkVariants.tsx`. Kept inline-default
  // so existing client-only templates don't need to import a component.
  const wordmarkNode = wordmark ?? <GradientText style={wordmarkTextStyle}>Qleex</GradientText>;
  return (
    <html lang={lang} dir="ltr" {...{ 'data-th-lang': 'langTag' }}>
      <Head>
        <HeadMeta />
        <style dangerouslySetInnerHTML={{ __html: v2kStyleBlock }} />
      </Head>
      <Preview>{'[[${previewText}]]'}</Preview>
      <Body style={bodyStyle} className="qleex-bg">
        <table role="presentation" cellPadding={0} cellSpacing={0} border={0} style={outerPaddingTable}>
          <tbody>
            <tr>
              <td align="center">
                <Container style={containerStyle}>
                  {/* Wordmark — audience-aware (default = client gradient) */}
                  <Section style={wordmarkSectionStyle} className="qleex-card">
                    {wordmarkNode}
                  </Section>
                  {/* 4px full-width violet→gold gradient bar */}
                  <Section style={gradientBarSectionStyle}>
                    <table role="presentation" width="100%" cellPadding={0} cellSpacing={0} border={0}>
                      <tbody>
                        <tr>
                          <td height={4} style={gradientBarTdStyle}>&nbsp;</td>
                        </tr>
                      </tbody>
                    </table>
                  </Section>
                  {children}
                </Container>
              </td>
            </tr>
          </tbody>
        </table>
      </Body>
    </html>
  );
}
