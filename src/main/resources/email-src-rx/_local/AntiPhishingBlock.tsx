/**
 * AntiPhishingBlock — Mercury-style trust callout for security emails.
 *
 * Visual: 3px gold left-stripe, cream background #FBF7EE, bold title +
 * explanatory body. Mirrors the proven anti-phishing language pattern from
 * Mercury / Apple Pay / banks.
 *
 * Used in: otp-login, magic-link-login, new-device-login, password-changed,
 * email-change-{alert,verify}, account-locked.
 *
 * Pass title + body as bridge nodes (<I18n k="..." />) so Thymeleaf can
 * localize. Title should be one short imperative sentence ("Никому не
 * сообщайте этот код."), body the explanatory bit ("Сотрудники Qleex
 * никогда не запрашивают код по телефону, в чате или в соцсетях.").
 *
 * Part of v2k motif. See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { Section } from '@react-email/components';
import { colorsV2, spacingV2 } from './tokensV2.js';

interface AntiPhishingBlockProps {
  title: ReactNode;
  body: ReactNode;
}

const wrapperStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
} as const;

const innerTdStyle = {
  backgroundColor: colorsV2.warnBg, // #FBF7EE
  borderLeft: `3px solid ${colorsV2.gradientEnd}`,
  padding: '16px 20px',
} as const;

const titleStyle = {
  margin: '0 0 4px 0',
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  fontWeight: 700 as const,
  color: colorsV2.warnTitle,
} as const;

const bodyStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: colorsV2.warnBody,
} as const;

export function AntiPhishingBlock({ title, body }: AntiPhishingBlockProps) {
  return (
    <Section style={wrapperStyle} className="qleex-card">
      <table
        align="center"
        width="100%"
        border={0}
        cellPadding={0}
        cellSpacing={0}
        role="presentation"
        className="qleex-warn-box"
      >
        <tbody>
          <tr>
            <td bgcolor={colorsV2.warnBg} style={innerTdStyle}>
              <p style={titleStyle} className="qleex-warn-text">
                {title}
              </p>
              <p style={bodyStyle} className="qleex-warn-body">
                {body}
              </p>
            </td>
          </tr>
        </tbody>
      </table>
    </Section>
  );
}
