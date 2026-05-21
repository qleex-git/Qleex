/**
 * TIP_RECEIPT email — v2k motif. Gold amount. Composes from primitives in
 * `_local/`. See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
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
  padding: `0 ${spacingV2.cardPadding} 12px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const amountTextStyle = {
  margin: 0,
  fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
  fontSize: '46px',
  lineHeight: '56px',
  fontWeight: 700 as const,
  color: colorsV2.gold,
  letterSpacing: '-0.01em',
} as const;

const masterLineStyle = {
  margin: '8px 0 0 0',
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: colorsV2.dark,
  fontWeight: 500 as const,
} as const;

const metaStyle = {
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

export default function TipReceipt(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="tipReceipt.smallCapsLabel" />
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
        <Text style={amountTextStyle}>
          {'[[${amount}]] [[${currencyLabel}]]'}
        </Text>
        <Text style={masterLineStyle} className="qleex-text-bright">
          {'[[#{tipReceipt.toMaster}]] [[${masterDisplayName}]]'}
        </Text>
        <Text style={metaStyle} className="qleex-mute">
          {'[[${paidAt}]] · [[${maskedPayment}]]'}
        </Text>
      </Section>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${fiscalReceiptUrl}]]'}
          label={'[[#{paymentReceipt.fiscalLink}]]'}
          mode="violet"
          width={280}
        />
      </Section>

      <LegalFooter />
    </LayoutV2>
  );
}
