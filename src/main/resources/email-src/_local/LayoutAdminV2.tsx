/**
 * LayoutAdminV2 — email shell for admin OTP sign-in (admin.qleex.com).
 *
 * Mirrors `~/Documents/projects/qleex-web/src/features/auth/AdminAuthPage.tsx`
 * verified 2026-05-22 against rendered DOM at admin.localhost:3000/auth:
 *   - Page bg: `bg-[#fafafa]` (light cool gray — distinct from client lavender)
 *   - Top stripe: `inset-x-0 top-0 h-[3px] bg-foreground` (3px dark band — the
 *     defining admin motif, sets the "this is the staff console" tone)
 *   - Wordmark: plain bold "Qleex" 32px text-foreground + uppercase tracked
 *     "Администрирование" subtitle (admin.qleex.com auth-page header)
 *   - Card: white with `border-border-rest` and `shadow-sm`
 *   - Button (admin variant): `bg-foreground` (dark, not violet) — this is
 *     the only auth page where the CTA is black; mirrored by adminCta token.
 *
 * Email port: keep the 3px top stripe + #fafafa frame; card stays white
 * with subtle violet shadow (consistent across all Layouts). Wordmark uses
 * WordmarkAdmin. The 4px violet→gold gradient bar is REPLACED by a 3px
 * solid dark stripe to match the auth page's top-of-page accent.
 */
import type { ReactNode } from 'react';
import { Body, Container, Head, Preview, Section } from '@react-email/components';
import { HeadMeta } from '@qleex/email-components/components/HeadMeta';
import { fonts } from '@qleex/email-components/tokens';
import { colorsV2, spacingV2 } from './tokensV2.js';
import { WordmarkAdmin } from './WordmarkVariants.js';

interface LayoutAdminV2Props {
  lang?: 'ru' | 'en';
  children: ReactNode;
}

const ADMIN_BG = '#fafafa'; // cool light gray — matches AdminAuthPage `bg-[#fafafa]`
const ADMIN_FG = '#1A1625'; // dark slate-violet — admin accent + button color
const ADMIN_BORDER = '#E5E5E5'; // border-border-rest

const bodyStyle = {
  margin: 0,
  padding: 0,
  fontFamily: fonts.body,
  backgroundColor: ADMIN_BG,
} as const;

const outerPaddingTable = {
  width: '100%',
  padding: `${spacingV2.bodyOuterPadding} 0`,
} as const;

const containerStyle = {
  maxWidth: spacingV2.emailWidth,
  margin: '0 auto',
  backgroundColor: colorsV2.surfaceCard,
  boxShadow: '0 12px 40px rgba(26, 22, 37, 0.06), 0 2px 8px rgba(26, 22, 37, 0.04)',
  borderRadius: '20px',
  border: `1px solid ${ADMIN_BORDER}`,
  overflow: 'hidden' as const,
} as const;

// 3px solid dark stripe — the defining admin motif. Replaces the 4px
// violet→gold gradient bar from LayoutV2.
const topStripeSectionStyle = { padding: 0, margin: 0 } as const;
const topStripeTdStyle = {
  height: '3px',
  backgroundColor: ADMIN_FG,
  lineHeight: '0',
  fontSize: '0',
} as const;

const wordmarkSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `56px ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const adminStyleBlock = `
  .qleex-text-mso { mso-line-height-rule: exactly; }
  .qleex-tnum {
    font-variant-numeric: tabular-nums;
    -moz-font-feature-settings: "tnum";
    -webkit-font-feature-settings: "tnum";
    font-feature-settings: "tnum";
  }
  /* 2026-05-22: admin utility palette — strip gold/violet accents in
     light mode. Admin auth-page treats all interactive surfaces as
     dark/foreground (bg-foreground button, no gold accents). Mirror
     here via .qleex-admin parent class so SmallCapsLabel, CodeFrame,
     ActionLinks switch to dark tones without touching other audiences. */
  .qleex-admin .qleex-gold-cap { color: #6E6188 !important; }
  .qleex-admin td.qleex-frame-gold,
  .qleex-admin .qleex-card td.qleex-frame-gold { background-color: #1A1625 !important; }
  .qleex-admin td.qleex-tile,
  .qleex-admin .qleex-card td.qleex-tile { background-color: #F5F4F7 !important; }
  .qleex-admin .qleex-tile-digit { color: #1A1625 !important; }
  .qleex-admin .qleex-action-link { color: #1A1625 !important; }
  /* Anti-phishing warn-box: gold cream → neutral light gray. Keep the
     warning role (slightly darker bg than card, dark text) but drop the
     gold tone entirely. */
  .qleex-admin .qleex-warn-box,
  .qleex-admin .qleex-warn-box td { background-color: #F5F4F7 !important; border-color: #E5E5E5 !important; }
  .qleex-admin .qleex-warn-text { color: #1A1625 !important; }
  .qleex-admin .qleex-warn-body { color: #6E6188 !important; }

  /* Dark mode for admin — strictly neutral palette (no gold/violet).
     Use the same dark slate-violet as the master Layout but without any
     decorative accent colors. Keeps "this is the staff console" utility
     tone even when the recipient's OS is in dark mode. */
  @media (prefers-color-scheme: dark) {
    .qleex-admin .qleex-bg { background-color: #0a0a0f !important; }
    .qleex-admin .qleex-card,
    .qleex-admin .qleex-card td { background-color: #15151A !important; }
    .qleex-admin .qleex-text { color: #FAFAF8 !important; }
    .qleex-admin .qleex-text-secondary { color: #BDBDC7 !important; }
    .qleex-admin .qleex-text-bright { color: #FAFAF8 !important; }
    .qleex-admin .qleex-mute { color: #8E8E99 !important; }
    .qleex-admin .qleex-footer-bg,
    .qleex-admin .qleex-footer-bg td { background-color: #050507 !important; }
    .qleex-admin .qleex-divider { border-color: #2A2A33 !important; }
    .qleex-admin .qleex-gold-cap { color: #8E8E99 !important; }
    /* OTP frame: white frame on dark bg — clean utility look */
    .qleex-admin td.qleex-frame-gold,
    .qleex-admin .qleex-card td.qleex-frame-gold { background-color: #FAFAF8 !important; }
    .qleex-admin td.qleex-tile,
    .qleex-admin .qleex-card td.qleex-tile { background-color: #1F1F26 !important; }
    .qleex-admin .qleex-tile-digit { color: #FAFAF8 !important; }
    .qleex-admin .qleex-action-link { color: #BDBDC7 !important; }
    .qleex-admin .qleex-warn-box,
    .qleex-admin .qleex-warn-box td { background-color: #1F1F26 !important; border-color: #2A2A33 !important; }
    .qleex-admin .qleex-warn-text { color: #FAFAF8 !important; }
    .qleex-admin .qleex-warn-body { color: #BDBDC7 !important; }
    /* WORDMARK + PILL INVERSION (2026-05-22 per user — invisible on dark).
       Light mode: dark wordmark "Qleex" + dark pill bg + white pill text.
       Dark mode: WHITE wordmark + WHITE pill bg + dark pill text. */
    .qleex-admin .qleex-admin-wordmark { color: #FAFAF8 !important; }
    .qleex-admin .qleex-admin-pill { background-color: #FAFAF8 !important; color: #1A1625 !important; }
    /* 3px top stripe: dark → light in dark mode (mirrors bg-foreground
       flipping to its dark-mode counterpart in qleex-web). */
    .qleex-admin .qleex-admin-stripe { background-color: #FAFAF8 !important; }
  }
`;

export function LayoutAdminV2({ lang = 'ru', children }: LayoutAdminV2Props) {
  return (
    <html lang={lang} dir="ltr" {...{ 'data-th-lang': 'langTag' }}>
      <Head>
        <HeadMeta />
        <style dangerouslySetInnerHTML={{ __html: adminStyleBlock }} />
      </Head>
      <Preview>{'[[${previewText}]]'}</Preview>
      <Body style={bodyStyle} className="qleex-admin qleex-bg">
        <table role="presentation" cellPadding={0} cellSpacing={0} border={0} style={outerPaddingTable}>
          <tbody>
            <tr>
              <td align="center">
                <Container style={containerStyle}>
                  {/* 3px solid dark stripe — admin auth-page motif */}
                  <Section style={topStripeSectionStyle}>
                    <table role="presentation" width="100%" cellPadding={0} cellSpacing={0} border={0}>
                      <tbody>
                        <tr>
                          <td height={3} className="qleex-admin-stripe" style={topStripeTdStyle}>&nbsp;</td>
                        </tr>
                      </tbody>
                    </table>
                  </Section>
                  <Section style={wordmarkSectionStyle} className="qleex-card">
                    <WordmarkAdmin />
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
