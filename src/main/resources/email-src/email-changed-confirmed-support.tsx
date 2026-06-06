/**
 * EMAIL_CHANGED_CONFIRMED — ADMIN recipient (sent to BOTH old + new admin email).
 *
 * Operational closure (NOT a security alert) — confirms the swap finished
 * successfully. Etalon = otp-login-admin: LayoutSupportV2 + no HeroHeading.
 * "newEmail" highlight color uses utility dark instead of violet to match
 * admin palette (.qleex-action-link override in LayoutSupportV2).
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

const newEmailSpanStyle = {
  // Inline default = brand violet; .qleex-admin .qleex-action-link CSS
  // overrides to dark slate-violet (#1A1625) at render time — utility tone.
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

export default function EmailChangedConfirmedSupport(): ReactNode {
  return (
    <LayoutSupportV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="emailChangedConfirmedSupport.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="emailChangedConfirmedSupport.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="emailChange.from" />} value={<Var k="oldEmail" />} />
        <InfoRow
          label={<I18n k="emailChange.to" />}
          value={
            <span style={newEmailSpanStyle} className="qleex-action-link">
              <Var k="newEmail" />
            </span>
          }
        />
        <InfoRow label={<I18n k="security.when" />} value={<Var k="changedAt" />} last />
      </InfoCard>

      <Section style={helpSectionStyle} className="qleex-card">
        <Text style={helpTextStyle} className="qleex-mute">
          <I18n k="emailChange.confirmedHelp" />
        </Text>
      </Section>

      <LegalFooter />
    </LayoutSupportV2>
  );
}
