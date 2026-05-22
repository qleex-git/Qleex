/**
 * REMINDER_24H email — v2k motif, CLIENT recipient (light theme).
 *
 * Master recipients route to `reminder-24h-master.tsx` via NotificationContentBuilder.
 * Split 2026-05-22: master gets full dark theme mirroring master.qleex.com auth
 * page (LayoutMasterV2 + WordmarkPro), while client keeps the canonical
 * violet→gold gradient on lavender. Keeping the two paths in separate files
 * is cleaner than smuggling a Layout switch through Thymeleaf conditionals.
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
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function Reminder24h(): ReactNode {
  // CLIENT recipient — default LayoutV2 (light theme, violet→gold "Qleex"
  // gradient wordmark). Master recipient routes to reminder-24h-master.tsx.
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="reminder24h.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="reminder24h.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="reminder24h.intro.client" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow label={<I18n k="booking.master" />} value={<Var k="counterpartyDisplayName" />} />
        <InfoRow label={<I18n k="booking.when" />} value={<Var k="startsAt" />} last />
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
