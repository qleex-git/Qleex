/**
 * REFUND_FAILED — SUPPORT recipient. Automatic refund didn't go through
 * — needs manual capture from the support team. Triggers: refund
 * reconcile-scheduler when retries exhausted with provider error.
 *
 * Brick CTA — action required immediately.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutSupportV2 } from './_local/LayoutSupportV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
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
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function RefundFailedSupport(): ReactNode {
  return (
    <LayoutSupportV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="refundFailedSupport.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="refundFailedSupport.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="refund.paymentId" />} value={<Var k="paymentId" />} />
        <InfoRow label={<I18n k="ticket.customer" />} value={<Var k="customerName" />} />
        <InfoRow label={<I18n k="refund.amount" />} value={<Var k="amount" />} />
        <InfoRow label={<I18n k="refund.providerError" />} value={<Var k="providerError" />} last />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2 href={'[[${ctaUrl}]]'} label={'[[${ctaLabel}]]'} mode="brick" width={280} />
      </Section>

      <LegalFooter />
    </LayoutSupportV2>
  );
}
