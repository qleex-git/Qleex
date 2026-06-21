/**
 * REBOOK_REMINDER email — v2k motif. Win-back / retention nudge sent by the
 * automated rebook engine (com.qleex.retention) to a lapsed client. Gentle, no
 * urgency block (unlike abandoned-booking-recovery). Composes from primitives
 * in `_local/`. See `email-v2k-motif.md`.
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

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `16px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function RebookReminder(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="rebookReminder.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="rebookReminder.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="rebookReminder.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow label={<I18n k="booking.master" />} value={<Var k="masterDisplayName" />} />
        <InfoRow
          label={<I18n k="booking.when" />}
          value={<Var k="suggestedTimeDisplay" />}
          last
        />
      </InfoCard>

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
