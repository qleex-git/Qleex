/**
 * ADMIN_ROLE_GRANTED — admin-unique. Sent to a user who has just been
 * granted ADMIN / SUPER_ADMIN / SUPPORT role by another super-admin.
 * Operational closure + acknowledgement; mentions the grantor + scope.
 *
 * Etalon = otp-login-admin. Anti-phishing block reinforces the
 * accountability path ("if this wasn't approved by you...").
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutAdminV2 } from './_local/LayoutAdminV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { AntiPhishingBlock } from './_local/AntiPhishingBlock.js';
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
  lineHeight: '22px',
  color: '#6B5F85',
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function AdminRoleGrantedAdmin(): ReactNode {
  return (
    <LayoutAdminV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="adminRoleGrantedAdmin.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="adminRoleGrantedAdmin.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="adminRole.role" />} value={<Var k="grantedRole" />} />
        <InfoRow label={<I18n k="adminRole.grantedBy" />} value={<Var k="grantedBy" />} />
        <InfoRow label={<I18n k="security.when" />} value={<Var k="grantedAt" />} last />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="black"
          width={260}
        />
      </Section>

      <AntiPhishingBlock
        title={<I18n k="adminRoleGrantedAdmin.antiPhishingTitle" />}
        body={<I18n k="adminRoleGrantedAdmin.antiPhishingBody" />}
      />

      <LegalFooter />
    </LayoutAdminV2>
  );
}
