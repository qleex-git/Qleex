/**
 * AFTERCARE_INSTRUCTIONS email — v2k motif. Post-service aftercare from master.
 * instructionsHtml is server-sanitised via allow-list (master-input layer);
 * Raw bridge emits unescaped so paragraph breaks + bullet lists survive.
 * Composes from primitives in `_local/`. See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { I18n, Raw, Var } from '@qleex/email-components/bridge';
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

const instructionsSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `16px ${spacingV2.cardPadding} 16px ${spacingV2.cardPadding}`,
} as const;

const instructionsTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '24px',
  color: colorsV2.dark,
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function AftercareInstructions(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="aftercare.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="aftercareInstructions.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="aftercareInstructions.intro" args={['masterDisplayName']} />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow label={<I18n k="booking.master" />} value={<Var k="masterDisplayName" />} last />
      </InfoCard>

      <Section style={instructionsSectionStyle} className="qleex-card">
        <Text style={instructionsTextStyle} className="qleex-text-bright">
          <Raw k="instructionsHtml" />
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
