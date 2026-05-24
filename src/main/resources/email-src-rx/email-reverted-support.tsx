/**
 * EMAIL_REVERTED — ADMIN recipient (sent to BOTH old + new admin email).
 *
 * Closure when an email-change is rolled back via the 24h revert flow.
 * Etalon = otp-login-admin: LayoutSupportV2 + no HeroHeading.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutSupportV2 } from './_local/LayoutSupportV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#6B5F85',
} as const;

const restoredEmailSpanStyle = {
  color: colorsV2.violet,
  fontWeight: 600 as const,
} as const;

const helpSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `16px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const helpTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#6E6188',
} as const;

export default function EmailRevertedSupport(): ReactNode {
  return (
    <LayoutSupportV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="emailRevertedSupport.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="emailRevertedSupport.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow
          label={<I18n k="security.restoredEmail" />}
          value={
            <span style={restoredEmailSpanStyle} className="qleex-action-link">
              <Var k="restoredEmail" />
            </span>
          }
        />
        <InfoRow label={<I18n k="security.when" />} value={<Var k="revertedAt" />} last />
      </InfoCard>

      <Section style={helpSectionStyle} className="qleex-card">
        <Text style={helpTextStyle} className="qleex-mute">
          <I18n k="security.revertHelp" />
        </Text>
      </Section>

      <LegalFooter />
    </LayoutSupportV2>
  );
}
