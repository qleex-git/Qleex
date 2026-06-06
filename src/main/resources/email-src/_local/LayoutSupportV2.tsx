/**
 * LayoutSupportV2 — email shell for SUPPORT recipients (support.qleex.com).
 *
 * BAKED 2026-05-22 from Style 4 (Bold modern / premium violet card)
 * after design review.
 *
 * Light theme:
 *   - Body bg: #F4F4F7 (cool light gray — neutral, no warm or violet wash)
 *   - 4px violet→gold gradient bar TOP of card (premium accent)
 *   - Card bg: #FAF7FF (very light violet tint — distinct from white)
 *   - Card border: 1.5px solid #7C3AED (brand violet)
 *   - Card shadow: 0 12px 50px rgba(124,58,237,0.20) (violet glow)
 *   - Card radius: 28px (more rounded — premium feel)
 *   - Wordmark: "Qleex" + white pill "Support" with violet text + violet outline
 *
 * Dark theme (NEW 2026-05-22 — neutral dark, NOT violet — per user feedback):
 *   - Body bg: #0F1014 (cool neutral dark — distinct from admin black + master slate)
 *   - Card bg: #16171C (one step lighter than body — readable layered surface)
 *   - Card border: stays #7C3AED (violet brand accent pops on neutral dark)
 *   - Card shadow: violet glow scales up for dramatic contrast
 *   - Pill stays white-with-violet — same in both modes (high contrast either way)
 *   - All gold/cream accents stripped to neutral grays
 *
 * Scoped overrides via `.qleex-support` parent class on Body — beats
 * inline styles via specificity-boosted !important. Same pattern as
 * LayoutAdminV2's `.qleex-admin` overrides.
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

const SUPPORT_BG = '#F4F4F7'; // cool light gray (Style 4 light)
const SUPPORT_CARD_BG = '#FAF7FF'; // very light violet tint
const SUPPORT_CARD_BORDER = '#7C3AED'; // brand violet 1.5px outline
const SUPPORT_CARD_SHADOW = '0 12px 50px rgba(124,58,237,0.20)';

const bodyStyle = {
  margin: 0,
  padding: 0,
  fontFamily: fonts.body,
  backgroundColor: SUPPORT_BG,
} as const;

const outerPaddingTable = {
  width: '100%',
  padding: `${spacingV2.bodyOuterPadding} 0`,
} as const;

const wrapperDivStyle = {
  maxWidth: spacingV2.emailWidth,
  margin: '0 auto',
  backgroundColor: SUPPORT_CARD_BG,
  boxShadow: SUPPORT_CARD_SHADOW,
  borderRadius: '28px', // Style 4: more rounded for premium feel
  border: `1.5px solid ${SUPPORT_CARD_BORDER}`,
  overflow: 'hidden' as const,
} as const;

const containerStyle = {
  maxWidth: spacingV2.emailWidth,
  margin: '0 auto',
  backgroundColor: SUPPORT_CARD_BG,
} as const;

const wordmarkSectionStyle = {
  backgroundColor: SUPPORT_CARD_BG,
  padding: `48px ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

// 4px violet→gold gradient bar at TOP of card (Style 4 motif).
const accentBarSectionStyle = { padding: 0, margin: 0 } as const;
const accentBarTdStyle = {
  height: '4px',
  backgroundColor: colorsV2.gradientStart, // #7C3AED solid fallback for Outlook
  backgroundImage: `linear-gradient(90deg, ${colorsV2.gradientStart} 0%, ${colorsV2.gradientEnd} 100%)`,
  lineHeight: '0',
  fontSize: '0',
} as const;

// Scoped support overrides — applied via `.qleex-support` parent class.
// Light-mode inline styles in primitives stay valid; dark-mode @media flips
// to neutral darks (no violet bg, no gold accents) per user feedback.
const supportStyleBlock = `
  .qleex-text-mso { mso-line-height-rule: exactly; }
  .qleex-tnum {
    font-variant-numeric: tabular-nums;
    -moz-font-feature-settings: "tnum";
    -webkit-font-feature-settings: "tnum";
    font-feature-settings: "tnum";
  }

  /* Light-mode: support uses violet-tinted card #FAF7FF instead of pure
     white — push the support .qleex-card override. */
  .qleex-support .qleex-card,
  .qleex-support .qleex-card td { background-color: ${SUPPORT_CARD_BG} !important; }

  /* Dark mode for support — neutral cool dark, NOT violet. The violet
     border + violet glow shadow give the brand accent without tinting
     the bg itself. Distinct from admin (pure black) + master (slate-
     violet) — support feels "calm neutral with violet edge". */
  @media (prefers-color-scheme: dark) {
    .qleex-support .qleex-bg { background-color: #0F1014 !important; }
    .qleex-support .qleex-card,
    .qleex-support .qleex-card td { background-color: #16171C !important; }
    .qleex-support .qleex-text { color: #FAFAF8 !important; }
    .qleex-support .qleex-text-secondary { color: #B8B9C4 !important; }
    .qleex-support .qleex-text-bright { color: #FAFAF8 !important; }
    .qleex-support .qleex-mute { color: #8B8C99 !important; }
    .qleex-support .qleex-footer-bg,
    .qleex-support .qleex-footer-bg td { background-color: #0A0B0E !important; }
    .qleex-support .qleex-divider { border-color: #25262C !important; }
    /* Gold-cap small-caps → neutral mute (no gold in dark either) */
    .qleex-support .qleex-gold-cap { color: #8B8C99 !important; }
    /* OTP frame: white on neutral dark — clean utility look */
    .qleex-support td.qleex-frame-gold,
    .qleex-support .qleex-card td.qleex-frame-gold { background-color: #FAFAF8 !important; }
    .qleex-support td.qleex-tile,
    .qleex-support .qleex-card td.qleex-tile { background-color: #20212A !important; }
    .qleex-support .qleex-tile-digit { color: #FAFAF8 !important; }
    /* Action links → light violet (brand accent visible in dark) */
    .qleex-support .qleex-action-link { color: #C4B5FD !important; }
    /* Warn-box (anti-phishing): neutral darker tile, no gold cream */
    .qleex-support .qleex-warn-box,
    .qleex-support .qleex-warn-box td { background-color: #20212A !important; border-color: #25262C !important; }
    .qleex-support .qleex-warn-text { color: #FAFAF8 !important; }
    .qleex-support .qleex-warn-body { color: #B8B9C4 !important; }
    /* 2026-05-22 user feedback: "Qleex" wordmark + "Панель поддержки"
       subtitle were invisible (dark text on dark card). Add class hooks
       to flip them in dark mode. */
    .qleex-support .qleex-support-wordmark { color: #FAFAF8 !important; }
    .qleex-support .qleex-support-subtitle { color: #B8B9C4 !important; }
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
      <Body style={bodyStyle} className="qleex-support qleex-bg">
        <table role="presentation" cellPadding={0} cellSpacing={0} border={0} style={outerPaddingTable}>
          <tbody>
            <tr>
              <td align="center">
                {/* Outer div for reliable rounded corners + overflow clip. */}
                <div style={wrapperDivStyle}>
                  <Container style={containerStyle}>
                    {/* 4px violet→gold gradient bar TOP of card (Style 4) */}
                    <Section style={accentBarSectionStyle}>
                      <table role="presentation" width="100%" cellPadding={0} cellSpacing={0} border={0}>
                        <tbody>
                          <tr>
                            <td height={4} style={accentBarTdStyle}>&nbsp;</td>
                          </tr>
                        </tbody>
                      </table>
                    </Section>
                    <Section style={wordmarkSectionStyle} className="qleex-card">
                      <WordmarkSupport />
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
