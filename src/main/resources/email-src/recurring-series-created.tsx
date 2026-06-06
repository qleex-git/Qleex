/**
 * RECURRING_SERIES_CREATED email — v2k motif. Series confirmation with
 * 4-row detail card. Composes from primitives in `_local/`.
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

const cancelHintSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `16px ${spacingV2.cardPadding} 4px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const cancelHintTextStyle = {
  margin: 0,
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

export default function RecurringSeriesCreated(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="recurringSeriesCreated.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="recurringSeriesCreated.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="recurringSeriesCreated.intro" args={['masterDisplayName']} />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow label={<I18n k="booking.master" />} value={<Var k="masterDisplayName" />} />
        <InfoRow label={<I18n k="recurring.intervalLabel" />} value={<Var k="intervalLabel" />} />
        <InfoRow label={<I18n k="recurring.dayOfWeekLabel" />} value={<Var k="dayOfWeekLabel" />} />
        <InfoRow label={<I18n k="recurring.timeLabel" />} value={<Var k="preferredTime" />} last />
      </InfoCard>

      <Section style={cancelHintSectionStyle} className="qleex-card">
        <Text style={cancelHintTextStyle} className="qleex-mute">
          <I18n k="recurring.cancelHint" />
        </Text>
      </Section>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="violet"
          width={240}
        />
      </Section>

      <LegalFooter />
    </LayoutV2>
  );
}
