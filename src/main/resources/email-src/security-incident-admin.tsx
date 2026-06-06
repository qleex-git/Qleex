/**
 * SECURITY_INCIDENT — admin-unique. High-priority security alert escalation
 * to the admin team. Triggers: EmailSuppressionGrowthGauge alarm, audit-
 * chain integrity break, anomalous failed-login spike, etc.
 *
 * Etalon = otp-login-admin + brick CTA (severity).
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
  padding: `0 ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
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

export default function SecurityIncidentAdmin(): ReactNode {
  return (
    <LayoutAdminV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="securityIncidentAdmin.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="securityIncidentAdmin.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="securityIncident.type" />} value={<Var k="incidentType" />} />
        <InfoRow label={<I18n k="securityIncident.severity" />} value={<Var k="severity" />} />
        <InfoRow label={<I18n k="security.when" />} value={<Var k="detectedAt" />} last />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="brick"
          width={280}
        />
      </Section>

      <AntiPhishingBlock
        title={<I18n k="securityIncidentAdmin.antiPhishingTitle" />}
        body={<I18n k="securityIncidentAdmin.antiPhishingBody" />}
      />

      <LegalFooter />
    </LayoutAdminV2>
  );
}
