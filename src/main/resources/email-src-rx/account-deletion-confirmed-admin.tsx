/**
 * ACCOUNT_DELETION_CONFIRMED — ADMIN recipient.
 *
 * Last email this admin account will ever receive; NO CTA. Etalon =
 * otp-login-admin. Rare in practice — admin deletion should require
 * out-of-band confirmation in real ops.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutAdminV2 } from './_local/LayoutAdminV2.js';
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

const recoverySectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `16px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const recoveryTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#6E6188',
} as const;

export default function AccountDeletionConfirmedAdmin(): ReactNode {
  return (
    <LayoutAdminV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="accountDeletionConfirmedAdmin.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="accountDeletionConfirmedAdmin.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow
          label={<I18n k="accountDeletion.requestedAt" />}
          value={<Var k="requestedAt" />}
        />
        <InfoRow
          label={<I18n k="accountDeletion.deletedAt" />}
          value={<Var k="deletedAt" />}
          last
        />
      </InfoCard>

      <Section style={recoverySectionStyle} className="qleex-card">
        <Text style={recoveryTextStyle} className="qleex-mute">
          <Var k="recoveryWindowText" />
        </Text>
      </Section>

      <LegalFooter />
    </LayoutAdminV2>
  );
}
