/**
 * ACCOUNT_WELCOME — ADMIN recipient.
 *
 * Rare in practice (admin accounts are seeded, not self-onboarded) but
 * kept symmetric with other admin lifecycle variants. Etalon =
 * otp-login-admin. CTA uses `mode="black"` to match admin auth-page.
 */
import type { ReactNode } from 'react';
import { I18n } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Hr, Section, Text } from '@react-email/components';
import { LayoutAdminV2 } from './_local/LayoutAdminV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { ButtonV2 } from './_local/ButtonV2.js';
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
  lineHeight: '24px',
  color: '#6B5F85',
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const smallPrintSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const dividerStyle = {
  width: '100%',
  border: 'none',
  borderTop: `1px solid ${colorsV2.hairlineFaint}`,
  margin: '0 0 16px 0',
} as const;

const smallPrintTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#6E6188',
} as const;

export default function AccountWelcomeAdmin(): ReactNode {
  return (
    <LayoutAdminV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="accountWelcomeAdmin.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="accountWelcomeAdmin.intro" />
        </Text>
      </Section>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="black"
          width={240}
        />
      </Section>

      <Section style={smallPrintSectionStyle} className="qleex-card">
        <Hr style={dividerStyle} className="qleex-divider" />
        <Text style={smallPrintTextStyle} className="qleex-mute">
          <I18n k="accountWelcomeAdmin.smallPrint" />
        </Text>
      </Section>

      <LegalFooter />
    </LayoutAdminV2>
  );
}
