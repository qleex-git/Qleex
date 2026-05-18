/**
 * ACCOUNT_WELCOME email — ADR 0012 Wave 3.2 port of `account-welcome.mjml`.
 *
 * Sent on user signup. Single-step welcome (multi-step drip lives in a
 * follow-up PR). Highlights the next action: discover masters / complete
 * profile. CTA in the heading card.
 *
 * Thymeleaf model:
 *   subject, previewText, heading, intro     — i18n / Kotlin-composed
 *   ctaUrl, ctaLabel                          — discover masters
 *   userDisplayName                           — interpolated in intro
 *   reasonForReceipt, manageUrl, …            — footer-common
 */
import { Hr, Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, TH, Var } from '@qleex/email-components/bridge';
import { Button } from '@qleex/email-components/components/Button';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const cardBottomStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `0 ${layout.cardPadding} 32px ${layout.cardPadding}`,
} as const;
const headingStyle = {
  color: colors.dark,
  fontSize: '26px',
  lineHeight: '34px',
  fontWeight: 600,
  margin: '0 0 8px 0',
  fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
} as const;
const introStyle = {
  color: colors.textSecondary,
  fontSize: '15px',
  lineHeight: '24px',
  margin: '0 0 24px 0',
} as const;
const muteStyle = {
  color: colors.textMuted,
  fontSize: '13px',
  lineHeight: '20px',
  margin: 0,
} as const;
const dividerStyle = { borderTop: `1px solid ${colors.borderRest}`, margin: '0 0 16px 0' } as const;

export default function AccountWelcome(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text">
          <Var k="heading" />
        </Text>
        <Text style={introStyle} className="qleex-text-secondary">
          <Var k="intro" />
        </Text>
        <Button href={TH.attr('ctaUrl')} label={`[[\${ctaLabel}]]`} width={220} />
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Hr style={dividerStyle} className="qleex-divider" />
        <Text style={muteStyle} className="qleex-mute">
          <I18n k="accountWelcome.smallPrint" />
        </Text>
      </Section>
      <LegalFooter />
    </Layout>
  );
}
