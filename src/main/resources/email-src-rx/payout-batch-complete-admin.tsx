/**
 * PAYOUT_BATCH_COMPLETE — admin-unique. End-of-cycle digest from
 * PayoutScheduler — total processed / succeeded / failed + amount sum.
 * Sent when at least one error occurred, or as an opt-in daily digest.
 *
 * Etalon = otp-login-admin.
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutAdminV2 } from './_local/LayoutAdminV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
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
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function PayoutBatchCompleteAdmin(): ReactNode {
  return (
    <LayoutAdminV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="payoutBatchCompleteAdmin.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <Show when="hasFailures">
            <I18n k="payoutBatchCompleteAdmin.intro.withFailures" />
          </Show>
          <Show when="allSucceeded">
            <I18n k="payoutBatchCompleteAdmin.intro.clean" />
          </Show>
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="payoutBatch.processed" />} value={<Var k="processedCount" />} />
        <InfoRow label={<I18n k="payoutBatch.succeeded" />} value={<Var k="succeededCount" />} />
        <InfoRow label={<I18n k="payoutBatch.failed" />} value={<Var k="failedCount" />} />
        <InfoRow label={<I18n k="payoutBatch.totalAmount" />} value={<Var k="totalAmount" />} last />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2 href={'[[${ctaUrl}]]'} label={'[[${ctaLabel}]]'} mode="black" width={260} />
      </Section>

      <LegalFooter />
    </LayoutAdminV2>
  );
}
