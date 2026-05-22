/**
 * PAYOUT_SETTINGS_REJECTED — MASTER recipient. Sent when admin rejects
 * the master's payout settings — master needs to resubmit with the
 * provided reason. Action-required = brick CTA.
 *
 * Uses LayoutMasterV2 (dark theme).
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutMasterV2 } from './_local/LayoutMasterV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `0 ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;
const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#C7BCDD',
} as const;
const reasonSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `0 ${spacingV2.cardPadding} 16px ${spacingV2.cardPadding}`,
} as const;
const reasonTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '14px',
  lineHeight: '22px',
  color: '#C7BCDD',
  fontStyle: 'italic' as const,
} as const;
const ctaSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `16px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function PayoutSettingsRejectedMaster(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="payoutSettingsRejectedMaster.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="payoutSettingsRejectedMaster.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="payoutSettingsRejectedMaster.intro" />
        </Text>
      </Section>

      <Show when="rejectReason">
        <Section style={reasonSectionStyle} className="qleex-card">
          <Text style={reasonTextStyle} className="qleex-text-secondary">
            <I18n k="payoutSettings.reasonPrefix" />{' '}
            <Var k="rejectReason" />
          </Text>
        </Section>
      </Show>

      <InfoCard>
        <InfoRow label={<I18n k="payoutSettings.status" />} value={<I18n k="payoutSettings.rejected" />} />
        <InfoRow label={<I18n k="security.when" />} value={<Var k="rejectedAt" />} last />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2 href={'[[${ctaUrl}]]'} label={'[[${ctaLabel}]]'} mode="brick" width={280} />
      </Section>

      <LegalFooter />
    </LayoutMasterV2>
  );
}
