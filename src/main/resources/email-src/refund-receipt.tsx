/**
 * REFUND_RECEIPT email — v2k motif. 54-ФЗ same 5-min window.
 * Minus-sign prefix on amount. Composes from primitives in `_local/`.
 * See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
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

const amountSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 8px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const amountLabelStyle = {
  margin: 0,
  fontFamily: "'Inter',-apple-system,BlinkMacSystemFont,sans-serif",
  fontSize: '11px',
  lineHeight: '14px',
  fontWeight: 700 as const,
  color: colorsV2.goldCap,
  letterSpacing: '0.32em',
  textTransform: 'uppercase' as const,
} as const;

const amountTextStyle = {
  margin: '8px 0 0 0',
  fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
  fontSize: '46px',
  lineHeight: '56px',
  fontWeight: 700 as const,
  color: colorsV2.dangerBrick,
  letterSpacing: '-0.01em',
} as const;

const refundedAtTextStyle = {
  margin: '4px 0 0 0',
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#6E6188',
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function RefundReceipt(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="refundReceipt.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <Var k="heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <Var k="intro" />
        </Text>
      </Section>

      <Section style={amountSectionStyle} className="qleex-card">
        <Text style={amountLabelStyle} className="qleex-gold-cap">
          <I18n k="refundReceipt.amountLabel" />
        </Text>
        <Text style={amountTextStyle}>
          {'−[[${amount}]] [[${currencyLabel}]]'}
        </Text>
        <Text style={refundedAtTextStyle} className="qleex-mute">
          <Var k="refundedAt" />
        </Text>
      </Section>

      <InfoCard paddingTop="16px">
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow label={<I18n k="booking.master" />} value={<Var k="masterDisplayName" />} />
        <InfoRow
          label={<I18n k="paymentReceipt.method" />}
          value={<Var k="maskedPayment" />}
          last
        />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${fiscalReceiptUrl}]]'}
          label={'[[#{refundReceipt.fiscalLink}]]'}
          mode="violet"
          width={280}
        />
      </Section>

      <LegalFooter />
    </LayoutV2>
  );
}
