/**
 * LayoutMasterV2 — dark-theme email shell for master-targeted emails.
 *
 * Mirrors `~/Documents/projects/qleex-web/src/features/auth/MasterAuthPage.tsx`
 * (verified 2026-05-22 against rendered DOM at master.localhost:3000/auth).
 *
 * Visual contract:
 *   - Body bg: dark gradient #0a0a0f → #020203 (solid #0a0a0f for Outlook).
 *   - Card bg: #0f0f14 (auth-page card uses rgba(255,255,255,0.03) over the
 *     dark body — we use solid #0f0f14 because rgba-on-dark composites the
 *     same colour, and email clients render rgba inconsistently).
 *   - Card border: 1px solid rgba(255,255,255,0.08) → solid #1F1A2A fallback.
 *   - Card shadow: 0 8px 40px rgba(0,0,0,0.5).
 *   - Wordmark: WordmarkPro (white "Qleex" + gold gradient "Master" pill).
 *   - Text: white default; secondary = rgba(255,255,255,0.4) → #6E6188 fallback.
 *
 * Why a separate component (not a `theme="dark"` prop on LayoutV2):
 *   - The 4px violet→gold gradient bar reads well on light AND dark; reused.
 *   - Card padding + structure identical; reused via the children slot.
 *   - But the inline `<style>` block overriding .qleex-* primitives needs a
 *     parent-class scope (.qleex-master) — adding that conditionally to
 *     LayoutV2 would litter that file with audience branching.
 *
 * Inner primitives: HeroHeading / SmallCapsLabel / InfoCard / ButtonV2 all
 * use the `.qleex-*` class hooks. The `<style>` block below scopes dark-theme
 * overrides under `.qleex-master`, beating the inline `color: #1A1625` etc.
 * via `!important`. The OS dark-mode @media is irrelevant here — master
 * emails render dark regardless of recipient's OS theme.
 */
import type { ReactNode } from 'react';
import { Body, Container, Head, Preview, Section } from '@react-email/components';
import { HeadMeta } from '@qleex/email-components/components/HeadMeta';
import { fonts } from '@qleex/email-components/tokens';
import { colorsV2, spacingV2 } from './tokensV2.js';
import { WordmarkPro } from './WordmarkVariants.js';

interface LayoutMasterV2Props {
  lang?: 'ru' | 'en';
  children: ReactNode;
}

const bodyStyle = {
  margin: 0,
  padding: 0,
  fontFamily: fonts.body,
  backgroundColor: '#0a0a0f', // Outlook solid; modern clients see gradient via inline image below
  backgroundImage: 'linear-gradient(180deg, #0a0a0f 0%, #020203 100%)',
  backgroundRepeat: 'no-repeat' as const,
} as const;

const outerPaddingTable = {
  width: '100%',
  padding: `${spacingV2.bodyOuterPadding} 0`,
} as const;

// 2026-05-22 (per user): match MasterAuthPage.tsx:341-345 card EXACTLY.
// Splitting into TWO styles because most browsers + email clients DON'T
// reliably round `<table>` corners — `border-radius` on table is hit-or-miss.
// The fix: wrap the inner content table in a `<div>` (divs round reliably)
// + `overflow:hidden` clips child corners. Container's table just provides
// width centering; the div handles visual treatment.
const wrapperDivStyle = {
  maxWidth: spacingV2.emailWidth,
  margin: '0 auto',
  backgroundColor: '#0f0f14',
  // rounded-2xl on auth page = 16px; bumped to 20px for email canvas scale.
  borderRadius: '20px',
  border: '1px solid #2A2640', // rgba(255,255,255,0.08) pre-composed over #0f0f14
  boxShadow: '0 8px 40px rgba(0,0,0,0.5), inset 0 1px 0 rgba(255,255,255,0.04)',
  overflow: 'hidden' as const,
} as const;

const containerStyle = {
  maxWidth: spacingV2.emailWidth,
  margin: '0 auto',
  backgroundColor: '#0f0f14',
} as const;

const wordmarkSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `56px ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subtitleStyle = {
  fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, sans-serif",
  fontSize: '14px',
  lineHeight: '20px',
  color: '#6E6188', // == rgba(255,255,255,0.4) over #0f0f14 (pre-composed)
  margin: '12px 0 0 0',
};

const gradientBarSectionStyle = { padding: 0, margin: 0 } as const;

const gradientBarTdStyle = {
  height: '4px',
  backgroundColor: colorsV2.gradientStart,
  backgroundImage: `linear-gradient(90deg, ${colorsV2.gradientStart} 0%, ${colorsV2.gradientEnd} 100%)`,
  lineHeight: '0',
  fontSize: '0',
} as const;

// Parent-scoped dark overrides — `.qleex-master` wraps the inner content
// so every `.qleex-*` primitive class hook flips to its dark-mode value
// regardless of the recipient's OS theme. Specificity matches the @media
// overrides in LayoutV2 (0,2,1 to beat `.qleex-card td` at 0,1,1).
const masterStyleBlock = `
  .qleex-text-mso { mso-line-height-rule: exactly; }
  .qleex-tnum {
    font-variant-numeric: tabular-nums;
    -moz-font-feature-settings: "tnum";
    -webkit-font-feature-settings: "tnum";
    font-feature-settings: "tnum";
  }
  /* Always-dark master overrides */
  .qleex-master .qleex-bg { background-color: #0a0a0f !important; }
  .qleex-master .qleex-card,
  .qleex-master .qleex-card td { background-color: #0f0f14 !important; }
  .qleex-master .qleex-text { color: #FAFAF8 !important; }
  .qleex-master .qleex-text-secondary { color: #C7BCDD !important; }
  .qleex-master .qleex-mute { color: #9C8FB8 !important; }
  .qleex-master .qleex-footer-bg,
  .qleex-master .qleex-footer-bg td { background-color: #050507 !important; }
  .qleex-master .qleex-divider { border-color: #1F1A2A !important; }
  .qleex-master .qleex-tile-digit { color: ${colorsV2.violetCodeDark} !important; }
  .qleex-master .qleex-warn-box,
  .qleex-master .qleex-warn-box td { background-color: ${colorsV2.warnBgDark} !important; }
  .qleex-master .qleex-warn-text { color: ${colorsV2.warnTitleDark} !important; }
  .qleex-master .qleex-warn-body { color: ${colorsV2.warnBodyDark} !important; }
  .qleex-master .qleex-gold-cap { color: ${colorsV2.goldCapDark} !important; }
  .qleex-master td.qleex-frame-gold,
  .qleex-master .qleex-card td.qleex-frame-gold { background-color: ${colorsV2.gradientEnd} !important; }
  .qleex-master td.qleex-tile,
  .qleex-master .qleex-card td.qleex-tile { background-color: ${colorsV2.violetTileDark} !important; }
  .qleex-master .qleex-text-bright { color: #FAFAF8 !important; }
  .qleex-master .qleex-action-link { color: ${colorsV2.actionLinkDark} !important; }
`;

export function LayoutMasterV2({ lang = 'ru', children }: LayoutMasterV2Props) {
  return (
    <html lang={lang} dir="ltr" {...{ 'data-th-lang': 'langTag' }}>
      <Head>
        <HeadMeta />
        <style dangerouslySetInnerHTML={{ __html: masterStyleBlock }} />
      </Head>
      <Preview>{'[[${previewText}]]'}</Preview>
      <Body style={bodyStyle} className="qleex-master qleex-bg">
        <table role="presentation" cellPadding={0} cellSpacing={0} border={0} style={outerPaddingTable}>
          <tbody>
            <tr>
              <td align="center">
                {/* Outer div wraps the Container — divs honor border-radius +
                    overflow:hidden across all major clients, tables don't. */}
                <div style={wrapperDivStyle}>
                  <Container style={containerStyle}>
                    {/* Wordmark — white "Qleex" + gold "Master" pill (auth-page exact) */}
                    <Section style={wordmarkSectionStyle} className="qleex-card">
                      <WordmarkPro />
                      <p style={subtitleStyle}>{'[[#{master.layout.subtitle}]]'}</p>
                    </Section>
                    {/* 4px violet→gold gradient bar */}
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
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </Body>
    </html>
  );
}
