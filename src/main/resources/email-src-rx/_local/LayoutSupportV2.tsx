/**
 * LayoutSupportV2 — email shell for support OTP sign-in (support.qleex.com).
 *
 * Mirrors `~/Documents/projects/qleex-web/src/features/auth/SupportAuthPage.tsx`
 * verified 2026-05-22 against rendered DOM at support.localhost:3000/auth:
 *   - Page bg: `bg-surface-base` (#FAFAF8 warm white — distinct from admin
 *     cool gray and client lavender)
 *   - Gold radial accent: `radial-gradient(ellipse 80% 60% at 50% 0%,
 *     rgba(var(--raw-gold-rgb),0.06) 0%, transparent 70%)` — soft gold wash
 *     at top of page, the defining support motif (warmth, helpfulness)
 *   - Wordmark: "Qleex Support" 24px semibold + "Панель поддержки" subtitle
 *     (auth page uses HeadphonesIcon — dropped in email since SVG icons
 *     render unreliably across mail clients)
 *   - Card: white with `rounded-2xl` and `border-border-rest`
 *   - Button: `bg-primary` (violet) — same as client + master
 *
 * Email port: keep warm white bg (#FAFAF8) + 4px gold-only gradient bar
 * at top (replacing the violet→gold bar from LayoutV2) to anchor the
 * gold-accent identity. Outlook MSO sees solid gold #D4AF37 fallback.
 */
import type { ReactNode } from 'react';
import { Body, Container, Head, Preview, Section } from '@react-email/components';
import { HeadMeta } from '@qleex/email-components/components/HeadMeta';
import { fonts } from '@qleex/email-components/tokens';
import { colorsV2, spacingV2 } from './tokensV2.js';
import { WordmarkSupport } from './WordmarkVariants.js';

interface LayoutSupportV2Props {
  lang?: 'ru' | 'en';
  children: ReactNode;
}

const SUPPORT_BG = '#FAFAF8'; // warm white — matches SupportAuthPage `bg-surface-base`

const bodyStyle = {
  margin: 0,
  padding: 0,
  fontFamily: fonts.body,
  backgroundColor: SUPPORT_BG,
  // Gold radial wash at top — RGBA→pre-composed solid for Outlook safety.
  // The auth page uses `rgba(var(--raw-gold-rgb), 0.06)` over warm white.
  // Most email clients ignore radial-gradient anyway, but modern ones
  // (Apple Mail, Gmail web) honor it — solid fallback stays warm white.
  backgroundImage:
    'radial-gradient(ellipse 80% 60% at 50% 0%, rgba(212,175,55,0.10) 0%, transparent 70%)',
  backgroundRepeat: 'no-repeat' as const,
} as const;

const outerPaddingTable = {
  width: '100%',
  padding: `${spacingV2.bodyOuterPadding} 0`,
} as const;

const containerStyle = {
  maxWidth: spacingV2.emailWidth,
  margin: '0 auto',
  backgroundColor: colorsV2.surfaceCard,
  boxShadow: '0 12px 40px rgba(212, 175, 55, 0.08), 0 2px 8px rgba(26, 22, 37, 0.04)',
  borderRadius: '20px',
  border: `1px solid ${colorsV2.hairlineFaint}`,
  overflow: 'hidden' as const,
} as const;

const wordmarkSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `48px ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

// 4px gold-only gradient bar (warmer than LayoutV2's violet→gold) —
// reinforces the support gold-accent identity at the card top.
const goldBarSectionStyle = { padding: 0, margin: 0 } as const;
const goldBarTdStyle = {
  height: '4px',
  backgroundColor: colorsV2.gradientEnd, // #D4AF37 Outlook solid fallback
  backgroundImage: `linear-gradient(90deg, #B8960C 0%, ${colorsV2.gradientEnd} 50%, #F0D78C 100%)`,
  lineHeight: '0',
  fontSize: '0',
} as const;

const supportStyleBlock = `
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
    td.qleex-frame-gold,
    .qleex-card td.qleex-frame-gold { background-color: ${colorsV2.gradientEnd} !important; }
    td.qleex-tile,
    .qleex-card td.qleex-tile { background-color: ${colorsV2.violetTileDark} !important; }
    .qleex-text-bright { color: #FAFAF8 !important; }
    .qleex-action-link { color: ${colorsV2.actionLinkDark} !important; }
  }
`;

export function LayoutSupportV2({ lang = 'ru', children }: LayoutSupportV2Props) {
  return (
    <html lang={lang} dir="ltr" {...{ 'data-th-lang': 'langTag' }}>
      <Head>
        <HeadMeta />
        <style dangerouslySetInnerHTML={{ __html: supportStyleBlock }} />
      </Head>
      <Preview>{'[[${previewText}]]'}</Preview>
      <Body style={bodyStyle} className="qleex-bg">
        <table role="presentation" cellPadding={0} cellSpacing={0} border={0} style={outerPaddingTable}>
          <tbody>
            <tr>
              <td align="center">
                <Container style={containerStyle}>
                  <Section style={wordmarkSectionStyle} className="qleex-card">
                    <WordmarkSupport />
                  </Section>
                  {/* 4px gold-only gradient bar */}
                  <Section style={goldBarSectionStyle}>
                    <table role="presentation" width="100%" cellPadding={0} cellSpacing={0} border={0}>
                      <tbody>
                        <tr>
                          <td height={4} style={goldBarTdStyle}>&nbsp;</td>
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
