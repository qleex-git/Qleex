/**
 * PAYOUT_SETTINGS_VERIFIED — MASTER recipient. Sent when admin verifies
 * the master's payout/bank settings → master can now receive payouts.
 *
 * Uses LayoutMasterV2 (dark theme) — recipient is the master, not admin.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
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
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;
const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#C7BCDD',
} as const;
const ctaSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function PayoutSettingsVerifiedMaster(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="payoutSettingsVerifiedMaster.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="payoutSettingsVerifiedMaster.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="payoutSettingsVerifiedMaster.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="payoutSettings.status" />} value={<I18n k="payoutSettings.verified" />} />
        <InfoRow label={<I18n k="security.when" />} value={<Var k="verifiedAt" />} last />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2 href={'[[${ctaUrl}]]'} label={'[[${ctaLabel}]]'} mode="violet" width={260} />
      </Section>

      <LegalFooter />
    </LayoutMasterV2>
  );
}
